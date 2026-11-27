package com.mygateapp.residents.service;

import com.mygateapp.audit.service.AuditService;
import com.mygateapp.auth.service.RefreshTokenService;
import com.mygateapp.common.MobileNumbers;
import com.mygateapp.common.Strings;
import com.mygateapp.exception.ApiException;
import com.mygateapp.exception.ErrorCode;
import com.mygateapp.flats.entity.Flat;
import com.mygateapp.flats.service.FlatService;
import com.mygateapp.residents.dto.HouseholdDtos;
import com.mygateapp.residents.entity.FamilyMember;
import com.mygateapp.residents.entity.FlatMembership;
import com.mygateapp.residents.entity.Pet;
import com.mygateapp.residents.repository.FamilyMemberRepository;
import com.mygateapp.residents.repository.FlatMembershipRepository;
import com.mygateapp.residents.repository.PetRepository;
import com.mygateapp.security.AccessService;
import com.mygateapp.security.Permission;
import com.mygateapp.security.UserAccess;
import com.mygateapp.users.entity.User;
import com.mygateapp.users.repository.UserRepository;
import com.mygateapp.users.service.UserService;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Household of a flat: family members (shared by every resident of the flat) and pets. A family member with app
 * access gets a FAMILY flat membership and signs in as a resident of the flat; removing the access ends that
 * membership and the member's sessions. Contract: Flutter {@code docs/API_INTEGRATION.md} ("Family members", "Pets").
 */
@Service
public class HouseholdService {

    static final int MAX_FAMILY_MEMBERS = 10;
    static final int MAX_PETS = 6;
    static final int PET_VACCINATION_MAX_YEARS = 3;

    private final FamilyMemberRepository familyMembers;
    private final FlatMembershipRepository flatMemberships;
    private final PetRepository pets;
    private final UserRepository users;
    private final UserService userService;
    private final ResidentService residents;
    private final FlatService flatService;
    private final RefreshTokenService refreshTokens;
    private final AccessService access;
    private final AuditService audit;
    private final JdbcTemplate jdbc;
    private final Clock clock;

    public HouseholdService(FamilyMemberRepository familyMembers, FlatMembershipRepository flatMemberships,
                            PetRepository pets, UserRepository users, UserService userService, ResidentService residents,
                            FlatService flatService, RefreshTokenService refreshTokens, AccessService access,
                            AuditService audit, JdbcTemplate jdbc, Clock clock) {
        this.familyMembers = familyMembers;
        this.flatMemberships = flatMemberships;
        this.pets = pets;
        this.users = users;
        this.userService = userService;
        this.residents = residents;
        this.flatService = flatService;
        this.refreshTokens = refreshTokens;
        this.access = access;
        this.audit = audit;
        this.jdbc = jdbc;
        this.clock = clock;
    }

    // ------------------------------------------------------------ family members

    /** Everyone living in the flat: registered residents first, then family members. */
    @Transactional(readOnly = true)
    public List<HouseholdDtos.FamilyMemberResponse> familyOf(UUID flatId) {
        access.requireResidentFlat(flatId, Permission.FAMILY_MANAGE);
        List<HouseholdDtos.FamilyMemberResponse> result = new ArrayList<>();
        for (FlatMembership m : flatMemberships.findActiveForFlat(flatId)) {
            if (m.getOccupancy() != FlatMembership.Occupancy.FAMILY) {
                User user = m.getUser();
                result.add(new HouseholdDtos.FamilyMemberResponse(m.getId(), user.displayName(), null, user.getMobile(),
                        false, true, user.getId(), true));
            }
        }
        familyMembers.findVisibleForFlat(flatId).forEach(f -> result.add(toResponse(f)));
        return result;
    }

    @Transactional
    public HouseholdDtos.FamilyMemberResponse addFamilyMember(UUID flatId, HouseholdDtos.FamilyMemberRequest request) {
        UserAccess.FlatAccess caller = access.requireResidentFlat(flatId, Permission.FAMILY_MANAGE);
        Flat flat = flatService.requireFlat(flatId);
        List<FamilyMember> current = familyMembers.findVisibleForFlat(flatId);
        if (current.size() >= MAX_FAMILY_MEMBERS) {
            throw new ApiException(ErrorCode.FAMILY_LIMIT_REACHED);
        }
        String mobile = validate(flatId, request, null);

        FamilyMember member = new FamilyMember();
        member.setFlatMembershipId(householdMembershipId(flatId, caller));
        member.setFlatId(flatId);
        member.setSocietyId(flat.getSocietyId());
        member.setCreatedBy(access.currentUserId());
        apply(member, request, mobile);
        familyMembers.save(member);
        if (request.appAccess()) {
            grantAccess(member, flat);
        }
        audit.record(flat.getSocietyId(), "FAMILY_MEMBER_ADDED", "FAMILY_MEMBER", member.getId(),
                member.getName() + " added to " + flat.toRef().label(), Map.of("appAccess", member.isAppAccess()));
        return toResponse(member);
    }

    @Transactional
    public HouseholdDtos.FamilyMemberResponse updateFamilyMember(UUID flatId, UUID memberId,
                                                                 HouseholdDtos.FamilyMemberRequest request) {
        access.requireResidentFlat(flatId, Permission.FAMILY_MANAGE);
        FamilyMember member = requireEditable(flatId, memberId);
        Flat flat = flatService.requireFlat(flatId);
        String mobile = validate(flatId, request, member.getId());

        boolean hadAccess = hasActiveAccess(member);
        boolean numberChanged = !Objects.equals(member.getMobile(), mobile);
        if (hadAccess && (!request.appAccess() || numberChanged)) {
            revokeAccess(member, "App access removed by the flat");
        }
        apply(member, request, mobile);
        if (request.appAccess() && !hasActiveAccess(member)) {
            grantAccess(member, flat);
        }
        if (!member.isMinor()) {
            cancelActiveKidPasses(member.getId());
        }
        return toResponse(member);
    }

    @Transactional
    public void removeFamilyMember(UUID flatId, UUID memberId) {
        access.requireResidentFlat(flatId, Permission.FAMILY_MANAGE);
        FamilyMember member = requireEditable(flatId, memberId);
        if (hasActiveAccess(member)) {
            revokeAccess(member, "Removed from the flat's family list");
        }
        cancelActiveKidPasses(member.getId());
        audit.record(member.getSocietyId(), "FAMILY_MEMBER_REMOVED", "FAMILY_MEMBER", member.getId(),
                member.getName() + " removed from the family list", Map.of());
        familyMembers.delete(member);
    }

    // --------------------------------------------------------------------- pets

    @Transactional(readOnly = true)
    public List<HouseholdDtos.PetResponse> petsOf(UUID flatId) {
        access.requireResidentFlat(flatId, Permission.FAMILY_MANAGE);
        return pets.findByFlatIdOrderByCreatedAt(flatId).stream().map(HouseholdDtos.PetResponse::of).toList();
    }

    @Transactional
    public HouseholdDtos.PetResponse addPet(UUID flatId, HouseholdDtos.PetRequest request) {
        access.requireResidentFlat(flatId, Permission.FAMILY_MANAGE);
        Flat flat = flatService.requireFlat(flatId);
        if (pets.countByFlatId(flatId) >= MAX_PETS) {
            throw new ApiException(ErrorCode.PET_LIMIT_REACHED);
        }
        Pet pet = new Pet();
        pet.setSocietyId(flat.getSocietyId());
        pet.setFlatId(flatId);
        pet.setCreatedBy(access.currentUserId());
        apply(pet, request);
        return HouseholdDtos.PetResponse.of(pets.save(pet));
    }

    @Transactional
    public HouseholdDtos.PetResponse updatePet(UUID flatId, UUID petId, HouseholdDtos.PetRequest request) {
        access.requireResidentFlat(flatId, Permission.FAMILY_MANAGE);
        Pet pet = pets.findByIdAndFlatId(petId, flatId).orElseThrow(() -> new ApiException(ErrorCode.PET_NOT_FOUND));
        apply(pet, request);
        return HouseholdDtos.PetResponse.of(pet);
    }

    @Transactional
    public void removePet(UUID flatId, UUID petId) {
        access.requireResidentFlat(flatId, Permission.FAMILY_MANAGE);
        Pet pet = pets.findByIdAndFlatId(petId, flatId).orElseThrow(() -> new ApiException(ErrorCode.PET_NOT_FOUND));
        pets.delete(pet);
    }

    // ------------------------------------------------------------------ helpers

    /** The member's mobile (normalised), after the contract's field rules. */
    private String validate(UUID flatId, HouseholdDtos.FamilyMemberRequest request, UUID editingId) {
        String mobile = MobileNumbers.normalizeOptional(request.mobile(), "mobile");
        if (request.appAccess() && mobile == null) {
            throw ApiException.field("mobile", "Add a mobile number to give app access.");
        }
        if (request.appAccess() && request.minor()) {
            throw ApiException.field("appAccess", "Children under 18 cannot get their own app access.");
        }
        if (mobile != null) {
            boolean takenByFamily = familyMembers.findVisibleForFlat(flatId).stream()
                    .anyMatch(f -> !f.getId().equals(editingId) && mobile.equals(f.getMobile()));
            boolean takenByResident = flatMemberships.findActiveForFlat(flatId).stream()
                    .filter(m -> m.getOccupancy() != FlatMembership.Occupancy.FAMILY)
                    .anyMatch(m -> mobile.equals(m.getUser().getMobile()));
            if (takenByFamily || takenByResident) {
                throw ApiException.field("mobile", "Someone in this flat already has this number.");
            }
        }
        return mobile;
    }

    private static void apply(FamilyMember member, HouseholdDtos.FamilyMemberRequest request, String mobile) {
        member.setName(request.name().trim());
        member.setRelation(request.relation().name());
        member.setMobile(mobile);
        member.setMinor(request.minor());
    }

    private void apply(Pet pet, HouseholdDtos.PetRequest request) {
        LocalDate until = request.vaccinatedUntil();
        if (until != null && until.isAfter(LocalDate.now(clock).plusYears(PET_VACCINATION_MAX_YEARS))) {
            throw ApiException.field("vaccinatedUntil", "Enter a date within the next " + PET_VACCINATION_MAX_YEARS + " years.");
        }
        pet.setName(request.name().trim());
        pet.setSpecies(request.species());
        pet.setBreed(Strings.trimToNull(request.breed()));
        pet.setVaccinatedUntil(until);
        pet.setNotes(Strings.trimToNull(request.notes()));
    }

    /**
     * Family members stay listed while the membership they were added under is active, so they are attached to a
     * registered resident (owner / tenant) of the flat rather than to a member who only has family app access.
     */
    private UUID householdMembershipId(UUID flatId, UserAccess.FlatAccess caller) {
        if (!FlatMembership.Occupancy.FAMILY.name().equals(caller.occupancy())) {
            return caller.flatMembershipId();
        }
        return flatMemberships.findActiveForFlat(flatId).stream()
                .filter(m -> m.getOccupancy() != FlatMembership.Occupancy.FAMILY)
                .map(FlatMembership::getId)
                .findFirst()
                .orElse(caller.flatMembershipId());
    }

    /** 404 for ids outside the flat, 403 for registered residents and for the caller's own record. */
    private FamilyMember requireEditable(UUID flatId, UUID memberId) {
        Optional<FamilyMember> found = familyMembers.findVisibleForFlat(flatId).stream()
                .filter(f -> f.getId().equals(memberId)).findFirst();
        if (found.isEmpty()) {
            boolean registered = flatMemberships.findActiveForFlat(flatId).stream()
                    .anyMatch(m -> m.getId().equals(memberId) && m.getOccupancy() != FlatMembership.Occupancy.FAMILY);
            throw new ApiException(registered ? ErrorCode.REGISTERED_RESIDENT_READ_ONLY : ErrorCode.FAMILY_MEMBER_NOT_FOUND);
        }
        FamilyMember member = found.get();
        if (hasActiveAccess(member) && access.currentUserId().equals(member.getUserId())) {
            throw new ApiException(ErrorCode.OWN_FAMILY_RECORD);
        }
        return member;
    }

    private boolean hasActiveAccess(FamilyMember member) {
        return member.isAppAccess() && accessMembership(member).map(FlatMembership::isActive).orElse(false);
    }

    private Optional<FlatMembership> accessMembership(FamilyMember member) {
        return member.getAccessMembershipId() == null ? Optional.empty()
                : flatMemberships.findById(member.getAccessMembershipId());
    }

    /** Creates (or reuses) the member's account and gives it an ACTIVE FAMILY membership of the flat. */
    private void grantAccess(FamilyMember member, Flat flat) {
        Optional<User> existing = users.findByCountryCodeAndMobile(MobileNumbers.DEFAULT_COUNTRY_CODE, member.getMobile());
        if (existing.isPresent()) {
            User user = existing.get();
            if (!user.isActive() || hasOtherAccount(user.getId())) {
                throw ApiException.field("mobile",
                        "This number already has a SafeGate account. Ask the society office to link it to your flat.");
            }
        }
        User user = userService.findOrCreate(MobileNumbers.DEFAULT_COUNTRY_CODE, member.getMobile(), member.getName(), null);
        FlatMembership membership = new FlatMembership();
        membership.setSocietyId(flat.getSocietyId());
        membership.setFlat(flat);
        membership.setUser(user);
        membership.setOccupancy(FlatMembership.Occupancy.FAMILY);
        membership.setStatus(FlatMembership.Status.ACTIVE);
        membership.setPrimary(true);
        membership.setRequestedBy(access.currentUserId());
        membership.setApprovedBy(access.currentUserId());
        membership.setApprovedAt(clock.instant());
        membership.setStartDate(LocalDate.now(clock));
        flatMemberships.save(membership);
        residents.syncSocietyMembership(flat.getSocietyId(), user.getId());

        member.setAppAccess(true);
        member.setUserId(user.getId());
        member.setAccessMembershipId(membership.getId());
        audit.record(flat.getSocietyId(), "FAMILY_ACCESS_GRANTED", "FAMILY_MEMBER", member.getId(),
                member.getName() + " can now sign in for " + flat.toRef().label(), Map.of("userId", user.getId()));
    }

    /** Ends the FAMILY membership and signs the member out everywhere. */
    private void revokeAccess(FamilyMember member, String reason) {
        accessMembership(member).filter(FlatMembership::isActive).ifPresent(membership -> {
            membership.setStatus(FlatMembership.Status.ENDED);
            membership.setEndDate(LocalDate.now(clock));
            membership.setEndReason(reason);
            membership.setPrimary(false);
            residents.syncSocietyMembership(membership.getSocietyId(), membership.getUser().getId());
            refreshTokens.revokeAll(membership.getUser().getId(), "FAMILY_ACCESS_REMOVED");
        });
        audit.record(member.getSocietyId(), "FAMILY_ACCESS_REMOVED", "FAMILY_MEMBER", member.getId(),
                "App access of " + member.getName() + " removed", Map.of());
        member.setAppAccess(false);
        member.setUserId(null);
        member.setAccessMembershipId(null);
    }

    /** True when the account already belongs to someone in a society or the platform. */
    private boolean hasOtherAccount(UUID userId) {
        Boolean other = jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM society_memberships WHERE user_id = ? AND status IN ('ACTIVE', 'PENDING'))
                    OR EXISTS (SELECT 1 FROM user_roles WHERE user_id = ?)
                """, Boolean.class, userId, userId);
        return Boolean.TRUE.equals(other);
    }

    /** A child who is removed, or no longer a minor, cannot use passes that have not started. */
    private void cancelActiveKidPasses(UUID memberId) {
        jdbc.update("""
                UPDATE kid_exit_passes SET status = 'CANCELLED', closed_at = ?, updated_at = ?, version = version + 1
                WHERE child_member_id = ? AND status = 'ACTIVE'
                """, java.sql.Timestamp.from(clock.instant()), java.sql.Timestamp.from(clock.instant()), memberId);
    }

    private HouseholdDtos.FamilyMemberResponse toResponse(FamilyMember f) {
        boolean access = hasActiveAccess(f);
        return new HouseholdDtos.FamilyMemberResponse(f.getId(), f.getName(), f.relationCode(), f.getMobile(), f.isMinor(),
                access, access ? f.getUserId() : null, false);
    }
}
