package com.mygateapp.domesticstaff.service;

import com.mygateapp.audit.service.AuditService;
import com.mygateapp.common.ActiveStatus;
import com.mygateapp.common.Ids;
import com.mygateapp.common.MobileNumbers;
import com.mygateapp.common.Pages;
import com.mygateapp.common.Strings;
import com.mygateapp.common.TimeRanges;
import com.mygateapp.common.dto.PageResponse;
import com.mygateapp.common.dto.Refs;
import com.mygateapp.common.dto.StatusRequest;
import com.mygateapp.domesticstaff.dto.StaffDtos;
import com.mygateapp.domesticstaff.entity.DomesticStaff;
import com.mygateapp.domesticstaff.entity.DomesticStaff.Approval;
import com.mygateapp.domesticstaff.entity.StaffAttendance;
import com.mygateapp.domesticstaff.entity.StaffFlatAssignment;
import com.mygateapp.domesticstaff.repository.StaffAssignmentRepository;
import com.mygateapp.domesticstaff.repository.StaffAttendanceRepository;
import com.mygateapp.domesticstaff.repository.StaffRepository;
import com.mygateapp.exception.ApiException;
import com.mygateapp.exception.ErrorCode;
import com.mygateapp.files.entity.StoredFile;
import com.mygateapp.files.service.FileService;
import com.mygateapp.flats.entity.Flat;
import com.mygateapp.flats.repository.FlatRepository;
import com.mygateapp.guards.entity.SocietyGate;
import com.mygateapp.guards.repository.GateRepository;
import com.mygateapp.notifications.entity.Notification;
import com.mygateapp.notifications.enums.NotificationType;
import com.mygateapp.notifications.service.NotificationService;
import com.mygateapp.residents.repository.FlatMembershipRepository;
import com.mygateapp.security.AccessService;
import com.mygateapp.security.GuardPermission;
import com.mygateapp.security.Permission;
import com.mygateapp.security.UserAccess;
import com.mygateapp.users.entity.User;
import com.mygateapp.users.repository.UserRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

/**
 * Domestic staff: registration by the office, or by residents for their own flat with the office's approval (V18);
 * visibility (residents of assigned flats, guards, the office) and gate attendance.
 */
@Service
public class DomesticStaffService {

    /** Registrations of one flat waiting for the office at once. */
    static final int MAX_PENDING_REGISTRATIONS_PER_FLAT = 5;
    /** People linked to one flat. */
    static final int MAX_STAFF_PER_FLAT = 20;
    /** People one resident may add to flats in 24 hours: stops trying numbers to find out who works where. */
    static final int MAX_RESIDENT_ADDS_PER_DAY = 10;

    private static final String ENTITY = "DOMESTIC_STAFF";

    private final StaffRepository staffRepository;
    private final StaffAssignmentRepository assignments;
    private final StaffAttendanceRepository attendance;
    private final FlatRepository flats;
    private final GateRepository gates;
    private final UserRepository users;
    private final FlatMembershipRepository flatMemberships;
    private final FileService files;
    private final NotificationService notifications;
    private final AccessService access;
    private final AuditService audit;
    private final Clock clock;

    public DomesticStaffService(StaffRepository staffRepository, StaffAssignmentRepository assignments,
                                StaffAttendanceRepository attendance, FlatRepository flats, GateRepository gates,
                                UserRepository users, FlatMembershipRepository flatMemberships, FileService files,
                                NotificationService notifications, AccessService access, AuditService audit, Clock clock) {
        this.staffRepository = staffRepository;
        this.assignments = assignments;
        this.attendance = attendance;
        this.flats = flats;
        this.gates = gates;
        this.users = users;
        this.flatMemberships = flatMemberships;
        this.files = files;
        this.notifications = notifications;
        this.access = access;
        this.audit = audit;
        this.clock = clock;
    }

    // ------------------------------------------------------------- admin CRUD

    @Transactional
    public StaffDtos.StaffResponse create(StaffDtos.StaffRequest request) {
        UUID societyId = access.resolveSocietyId(request.societyId());
        access.require(societyId, Permission.STAFF_CREATE);
        String mobile = MobileNumbers.normalize(MobileNumbers.DEFAULT_COUNTRY_CODE, request.mobile(), "mobile");
        if (staffRepository.existsBySocietyIdAndMobile(societyId, mobile)) {
            throw ApiException.field(ErrorCode.STAFF_MOBILE_TAKEN, "mobile", ErrorCode.STAFF_MOBILE_TAKEN.defaultMessage());
        }
        String pass = Strings.trimToNull(request.passNumber());
        if (pass != null && staffRepository.existsBySocietyIdAndPassNumber(societyId, pass)) {
            throw ApiException.field(ErrorCode.STAFF_PASS_TAKEN, "passNumber", ErrorCode.STAFF_PASS_TAKEN.defaultMessage());
        }
        DomesticStaff staff = new DomesticStaff();
        staff.setSocietyId(societyId);
        staff.setName(request.name().trim());
        staff.setMobile(mobile);
        staff.setCategory(request.category());
        staff.setPassNumber(pass);
        staff.setWorkingSince(request.workingSince());
        staff.setCreatedBy(access.currentUserId());
        staffRepository.save(staff);
        replaceAssignments(staff, request.flatIds());
        audit.record(societyId, "STAFF_CREATED", ENTITY, staff.getId(),
                staff.getName() + " registered as " + staff.getCategory().label(),
                Map.of("flats", request.flatIds() == null ? 0 : request.flatIds().size()));
        return officeView(staff);
    }

    @Transactional
    public StaffDtos.StaffResponse update(UUID id, StaffDtos.StaffRequest request) {
        DomesticStaff staff = requireStaff(id);
        access.require(staff.getSocietyId(), Permission.STAFF_EDIT);
        String mobile = MobileNumbers.normalize(MobileNumbers.DEFAULT_COUNTRY_CODE, request.mobile(), "mobile");
        if (!mobile.equals(staff.getMobile()) && staffRepository.existsBySocietyIdAndMobile(staff.getSocietyId(), mobile)) {
            throw ApiException.field(ErrorCode.STAFF_MOBILE_TAKEN, "mobile", ErrorCode.STAFF_MOBILE_TAKEN.defaultMessage());
        }
        String pass = Strings.trimToNull(request.passNumber());
        if (pass != null && !pass.equals(staff.getPassNumber())
                && staffRepository.existsBySocietyIdAndPassNumber(staff.getSocietyId(), pass)) {
            throw ApiException.field(ErrorCode.STAFF_PASS_TAKEN, "passNumber", ErrorCode.STAFF_PASS_TAKEN.defaultMessage());
        }
        staff.setName(request.name().trim());
        staff.setMobile(mobile);
        staff.setCategory(request.category());
        staff.setPassNumber(pass);
        staff.setWorkingSince(request.workingSince());
        if (request.flatIds() != null) {
            replaceAssignments(staff, request.flatIds());
        }
        audit.record(staff.getSocietyId(), "STAFF_UPDATED", ENTITY, id, staff.getName() + " updated", Map.of());
        return officeView(staff);
    }

    /**
     * Switches staff on or off. On a resident's registration that is not approved yet, switching it on approves it
     * and switching it off rejects it (STAFF_APPROVE): the existing staff page works as the approval queue.
     */
    @Transactional
    public StaffDtos.StaffResponse updateStatus(UUID id, StatusRequest request) {
        DomesticStaff staff = lockStaff(id);
        if (!staff.isApproved()) {
            access.require(staff.getSocietyId(), Permission.STAFF_APPROVE);
            if (request.status() == ActiveStatus.ACTIVE) {
                return approveRegistration(staff, null, request.reason());
            }
            if (staff.getApprovalStatus() == Approval.PENDING) {
                String reason = Strings.trimToNull(request.reason());
                return rejectRegistration(staff, reason == null ? "Not approved by the society office." : reason);
            }
            return officeView(staff);
        }
        access.require(staff.getSocietyId(), Permission.STAFF_EDIT);
        ActiveStatus previous = staff.getStatus();
        staff.setStatus(request.status());
        audit.record(staff.getSocietyId(), "STAFF_STATUS_CHANGED", ENTITY, id,
                staff.getName() + " " + previous + " -> " + request.status(),
                Map.of("reason", request.reason() == null ? "" : request.reason()));
        return officeView(staff);
    }

    @Transactional
    public StaffDtos.StaffResponse uploadPhoto(UUID id, MultipartFile photo) {
        DomesticStaff staff = requireStaff(id);
        UUID previous = staff.getPhotoFileId();
        // Residents add the photo of a registration until the office approves it (the office sees the face it
        // approves). The first photo is part of registering someone; replacing a photo (the face the gate checks) is
        // an edit.
        boolean ownRegistration = staff.isOpenRegistration() && isRegisteringResident(staff);
        boolean firstPhotoOfOwnEntry = previous == null && access.currentUserId().equals(staff.getCreatedBy())
                && access.hasPermission(staff.getSocietyId(), Permission.STAFF_CREATE);
        if (!ownRegistration && !firstPhotoOfOwnEntry) {
            access.require(staff.getSocietyId(), Permission.STAFF_EDIT);
        }
        StoredFile stored = files.storeImage(photo, StoredFile.Purpose.STAFF_PHOTO, staff.getSocietyId(), access.currentUserId());
        staff.setPhotoFileId(stored.getId());
        staffRepository.flush();
        if (previous != null) {
            files.delete(previous);
        }
        return ownRegistration ? residentView(staff) : officeView(staff);
    }

    // ---------------------------------------------------- the office decides on registrations

    @Transactional
    public StaffDtos.StaffResponse approve(UUID id, StaffDtos.ApproveRequest request) {
        DomesticStaff staff = lockStaff(id);
        access.require(staff.getSocietyId(), Permission.STAFF_APPROVE);
        return approveRegistration(staff, request == null ? null : request.passNumber(), request == null ? null : request.note());
    }

    @Transactional
    public StaffDtos.StaffResponse reject(UUID id, StaffDtos.RejectRequest request) {
        DomesticStaff staff = lockStaff(id);
        access.require(staff.getSocietyId(), Permission.STAFF_APPROVE);
        if (staff.getApprovalStatus() != Approval.PENDING) {
            throw new ApiException(ErrorCode.STAFF_REGISTRATION_CLOSED, "Only registrations waiting for approval can be rejected.");
        }
        return rejectRegistration(staff, request.reason().trim());
    }

    private StaffDtos.StaffResponse approveRegistration(DomesticStaff staff, String passNumber, String note) {
        if (staff.isApproved()) {
            throw new ApiException(ErrorCode.STAFF_REGISTRATION_CLOSED, "This person is already approved.");
        }
        String pass = Strings.trimToNull(passNumber);
        if (pass != null && !pass.equals(staff.getPassNumber())) {
            if (staffRepository.existsBySocietyIdAndPassNumber(staff.getSocietyId(), pass)) {
                throw ApiException.field(ErrorCode.STAFF_PASS_TAKEN, "passNumber", ErrorCode.STAFF_PASS_TAKEN.defaultMessage());
            }
            staff.setPassNumber(pass);
        }
        Approval previous = staff.getApprovalStatus();
        staff.setApprovalStatus(Approval.APPROVED);
        staff.setStatus(ActiveStatus.ACTIVE);
        decided(staff, Strings.trimToNull(note));
        staffRepository.flush();
        audit.record(staff.getSocietyId(), "STAFF_REGISTRATION_APPROVED", ENTITY, staff.getId(),
                staff.getName() + " approved as " + staff.getCategory().label(), Map.of("previous", previous.name()));
        notifyLinkedFlats(staff, staff.getName() + " approved",
                staff.getCategory().label() + " approved by the society office. Security can now let them in.");
        return officeView(staff);
    }

    private StaffDtos.StaffResponse rejectRegistration(DomesticStaff staff, String reason) {
        staff.setApprovalStatus(Approval.REJECTED);
        staff.setStatus(ActiveStatus.INACTIVE);
        decided(staff, reason.length() > 200 ? reason.substring(0, 200) : reason);
        staffRepository.flush();
        audit.record(staff.getSocietyId(), "STAFF_REGISTRATION_REJECTED", ENTITY, staff.getId(),
                staff.getName() + " not approved", Map.of("reason", staff.getDecisionNote()));
        notifyLinkedFlats(staff, staff.getName() + " not approved",
                "The society office did not approve this " + staff.getCategory().label().toLowerCase() + ": "
                        + staff.getDecisionNote());
        return officeView(staff);
    }

    private void decided(DomesticStaff staff, String note) {
        staff.setDecidedBy(access.currentUserId());
        staff.setDecidedAt(clock.instant());
        staff.setDecisionNote(note);
    }

    // ------------------------------------------------ residents register their domestic help

    /**
     * A resident adds domestic help to one of their flats. Someone new to the society waits for the office's approval
     * (INACTIVE until then); someone the society already approved is linked at once; the same person is never stored
     * twice (one row per mobile number per society).
     */
    @Transactional
    public StaffDtos.RegistrationResult register(StaffDtos.RegistrationRequest request) {
        UserAccess.FlatAccess flat = access.requireResidentFlat(request.flatId(), Permission.STAFF_REGISTER_OWN);
        UUID societyId = flat.societyId();
        UUID me = access.currentUserId();
        Instant now = clock.instant();
        String mobile = MobileNumbers.normalize(MobileNumbers.DEFAULT_COUNTRY_CODE, request.mobile(), "mobile");
        DomesticStaff staff = staffRepository.findBySocietyAndMobileForUpdate(societyId, mobile).orElse(null);
        if (staff != null && assignments.findActive(staff.getId(), flat.flatId()).isPresent()) {
            return new StaffDtos.RegistrationResult(StaffDtos.RegistrationOutcome.ALREADY_ADDED, residentView(staff));
        }
        requireRoomOnFlat(flat.flatId(), me, now);
        if (staff == null) {
            requireRoomForRegistration(flat.flatId());
            staff = new DomesticStaff();
            staff.setSocietyId(societyId);
            staff.setMobile(mobile);
            staff.setCreatedBy(me);
            submit(staff, request.name(), request.category(), request.workingSince(), flat.flatId(), me, now);
            try {
                staffRepository.saveAndFlush(staff);
            } catch (DataIntegrityViolationException e) {
                // Another resident registered the same number at the same moment.
                throw ApiException.field(ErrorCode.STAFF_MOBILE_TAKEN, "mobile", "Someone just registered this number. Try again.");
            }
            link(staff, flat.flatId(), me, now);
            submitted(staff, flat.flatId(), false);
            return new StaffDtos.RegistrationResult(StaffDtos.RegistrationOutcome.SUBMITTED, residentView(staff));
        }
        return switch (staff.getApprovalStatus()) {
            case APPROVED -> {
                if (staff.getStatus() != ActiveStatus.ACTIVE) {
                    throw new ApiException(ErrorCode.STAFF_INACTIVE,
                            "The society office has deactivated this person. Contact the office to add them.");
                }
                link(staff, flat.flatId(), me, now);
                linked(staff, flat.flatId());
                yield new StaffDtos.RegistrationResult(StaffDtos.RegistrationOutcome.LINKED, residentView(staff));
            }
            case PENDING -> {
                link(staff, flat.flatId(), me, now);
                linked(staff, flat.flatId());
                yield new StaffDtos.RegistrationResult(StaffDtos.RegistrationOutcome.LINKED_PENDING, residentView(staff));
            }
            case REJECTED, CANCELLED -> {
                // Registered before but not approved (or withdrawn): this resident's details go to the office again.
                requireRoomForRegistration(flat.flatId());
                submit(staff, request.name(), request.category(), request.workingSince(), flat.flatId(), me, now);
                link(staff, flat.flatId(), me, now);
                submitted(staff, flat.flatId(), true);
                yield new StaffDtos.RegistrationResult(StaffDtos.RegistrationOutcome.SUBMITTED, residentView(staff));
            }
        };
    }

    /**
     * Residents of the flat a registration was made for correct it while it waits for approval, or after a rejection
     * (which resubmits it).
     */
    @Transactional
    public StaffDtos.StaffResponse updateRegistration(UUID id, StaffDtos.RegistrationUpdate request) {
        DomesticStaff staff = lockStaff(id);
        if (!isRegisteringResident(staff)) {
            throw new ApiException(ErrorCode.ACCESS_DENIED, "Only residents of the flat that registered this person can change it.");
        }
        if (!staff.isOpenRegistration()) {
            throw new ApiException(ErrorCode.STAFF_REGISTRATION_CLOSED,
                    "Only registrations waiting for approval or rejected can be changed. Ask the society office.");
        }
        String mobile = MobileNumbers.normalize(MobileNumbers.DEFAULT_COUNTRY_CODE, request.mobile(), "mobile");
        if (!mobile.equals(staff.getMobile()) && staffRepository.existsBySocietyIdAndMobile(staff.getSocietyId(), mobile)) {
            throw ApiException.field(ErrorCode.STAFF_MOBILE_TAKEN, "mobile",
                    "This number is already registered in the society. Remove this entry and add them with that number.");
        }
        staff.setMobile(mobile);
        if (staff.getApprovalStatus() == Approval.REJECTED) {
            submit(staff, request.name(), request.category(), request.workingSince(), staff.getRegisteredFlatId(),
                    access.currentUserId(), clock.instant());
            staffRepository.flush();
            submitted(staff, staff.getRegisteredFlatId(), true);
        } else {
            staff.setName(request.name().trim());
            staff.setCategory(request.category());
            staff.setWorkingSince(request.workingSince());
            staffRepository.flush();
            audit.record(staff.getSocietyId(), "STAFF_REGISTRATION_UPDATED", ENTITY, id,
                    staff.getName() + " (" + staff.getCategory().label() + ") registration changed", Map.of());
        }
        return residentView(staff);
    }

    /**
     * A resident removes domestic help from their flat. A registration nobody has approved yet is withdrawn when no
     * flat is left.
     */
    @Transactional
    public void removeFromFlat(UUID staffId, UUID flatId) {
        UserAccess.FlatAccess flat = access.requireResidentFlat(flatId, Permission.STAFF_REGISTER_OWN);
        DomesticStaff staff = lockInSociety(staffId, flat.societyId());
        StaffFlatAssignment link = assignments.findActive(staffId, flatId)
                .orElseThrow(() -> new ApiException(ErrorCode.STAFF_NOT_FOUND, "This person is not linked to this flat."));
        link.setActive(false);
        link.setEndedAt(clock.instant());
        link.setEndedBy(access.currentUserId());
        assignments.flush();
        boolean withdrawn = false;
        if (staff.isOpenRegistration()) {
            List<StaffFlatAssignment> left = assignments.findActiveForStaff(List.of(staffId));
            if (left.isEmpty()) {
                staff.setApprovalStatus(Approval.CANCELLED);
                withdrawn = true;
            } else if (flatId.equals(staff.getRegisteredFlatId())) {
                // Another flat still wants them: its residents now look after the registration.
                left.stream().min((a, b) -> a.getAssignedAt().compareTo(b.getAssignedAt()))
                        .ifPresent(a -> staff.setRegisteredFlatId(a.getFlat().getId()));
            }
        }
        audit.record(staff.getSocietyId(), "STAFF_FLAT_UNLINKED", ENTITY, staffId,
                staff.getName() + " removed from " + flatLabel(flatId), Map.of("flatId", flatId, "withdrawn", withdrawn));
    }

    /** The resident's own domestic help: everyone linked to their flats, approved or not. */
    @Transactional(readOnly = true)
    public PageResponse<StaffDtos.StaffResponse> mine(Integer page, Integer size) {
        UUID societyId = access.currentSocietyId();
        if (!access.hasPermission(societyId, Permission.STAFF_VIEW_OWN)) {
            throw new ApiException(ErrorCode.ACCESS_DENIED);
        }
        Collection<UUID> flatIds = access.access().flatIdsIn(societyId);
        if (flatIds.isEmpty()) {
            throw new ApiException(ErrorCode.NOT_FLAT_RESIDENT);
        }
        Page<DomesticStaff> result = staffRepository.search(societyId, true, flatIds, null, null, null, null, null,
                Pages.of(page, size));
        Lookups lookups = lookups(result.getContent());
        return PageResponse.of(result, s -> toResponse(s, lookups, flatIds));
    }

    private void submit(DomesticStaff staff, String name, DomesticStaff.Category category, LocalDate workingSince,
                        UUID flatId, UUID by, Instant now) {
        staff.setName(name.trim());
        staff.setCategory(category);
        staff.setWorkingSince(workingSince);
        staff.setStatus(ActiveStatus.INACTIVE);
        staff.setApprovalStatus(Approval.PENDING);
        staff.setRegisteredFlatId(flatId);
        staff.setRegisteredBy(by);
        staff.setSubmittedAt(now);
        staff.setDecidedBy(null);
        staff.setDecidedAt(null);
        staff.setDecisionNote(null);
    }

    private void submitted(DomesticStaff staff, UUID flatId, boolean again) {
        String flat = flatLabel(flatId);
        audit.record(staff.getSocietyId(), again ? "STAFF_REGISTRATION_RESUBMITTED" : "STAFF_REGISTRATION_SUBMITTED",
                ENTITY, staff.getId(), staff.getName() + " (" + staff.getCategory().label() + ") registered by " + flat,
                Map.of("flatId", flatId));
        Set<UUID> approvers = new LinkedHashSet<>(access.userIdsWithPermission(staff.getSocietyId(), Permission.STAFF_APPROVE));
        notifications.notifyUsers(approvers, staff.getSocietyId(), NotificationType.GENERAL,
                "Domestic help to approve",
                staff.getName() + " (" + staff.getCategory().label() + ") was registered by " + flat + ".",
                Notification.ReferenceType.STAFF, staff.getId());
    }

    private void linked(DomesticStaff staff, UUID flatId) {
        audit.record(staff.getSocietyId(), "STAFF_FLAT_LINKED", ENTITY, staff.getId(),
                staff.getName() + " added to " + flatLabel(flatId), Map.of("flatId", flatId));
    }

    private void link(DomesticStaff staff, UUID flatId, UUID by, Instant now) {
        StaffFlatAssignment assignment = new StaffFlatAssignment();
        assignment.setSocietyId(staff.getSocietyId());
        assignment.setStaffId(staff.getId());
        assignment.setFlat(flats.getReferenceById(flatId));
        assignment.setAssignedAt(now);
        assignment.setAssignedBy(by);
        assignments.saveAndFlush(assignment);
    }

    private void requireRoomOnFlat(UUID flatId, UUID residentId, Instant now) {
        if (assignments.countActiveForFlat(flatId) >= MAX_STAFF_PER_FLAT) {
            throw new ApiException(ErrorCode.STAFF_FLAT_LIMIT);
        }
        if (assignments.countByAssignedByAndAssignedAtAfter(residentId, now.minus(Duration.ofDays(1))) >= MAX_RESIDENT_ADDS_PER_DAY) {
            throw new ApiException(ErrorCode.STAFF_ADD_LIMIT);
        }
    }

    private void requireRoomForRegistration(UUID flatId) {
        if (staffRepository.countByRegisteredFlatIdAndApprovalStatus(flatId, Approval.PENDING) >= MAX_PENDING_REGISTRATIONS_PER_FLAT) {
            throw new ApiException(ErrorCode.STAFF_REGISTRATION_LIMIT);
        }
    }

    /** A resident (with STAFF_REGISTER_OWN) of the flat the registration was made for. */
    private boolean isRegisteringResident(DomesticStaff staff) {
        return staff.getRegisteredFlatId() != null && access.isResidentOf(staff.getRegisteredFlatId())
                && access.hasPermission(staff.getSocietyId(), Permission.STAFF_REGISTER_OWN);
    }

    private void notifyLinkedFlats(DomesticStaff staff, String title, String body) {
        List<UUID> flatIds = assignments.findActiveForStaff(List.of(staff.getId())).stream()
                .map(a -> a.getFlat().getId()).toList();
        if (!flatIds.isEmpty()) {
            notifications.notifyUsers(flatMemberships.findActiveResidentUserIds(flatIds), staff.getSocietyId(),
                    NotificationType.DOMESTIC_HELP_UPDATE, title, body, Notification.ReferenceType.STAFF, staff.getId());
        }
    }

    private String flatLabel(UUID flatId) {
        return flats.findById(flatId).map(f -> f.toRef().label()).orElse("a flat");
    }

    // ------------------------------------------------------------------- reads

    /**
     * Staff list. The office sees everyone (and may filter by {@code approval}); guards and residents see active staff
     * only, residents just those of their own flats.
     */
    @Transactional(readOnly = true)
    public PageResponse<StaffDtos.StaffResponse> list(String q, DomesticStaff.Presence presence,
                                                      DomesticStaff.Category category, DomesticStaff.Approval approval,
                                                      Integer page, Integer size) {
        UUID societyId = access.currentSocietyId();
        Visibility visibility = visibility(societyId);
        Page<DomesticStaff> result = staffRepository.search(societyId, visibility.restricted(), Ids.orNil(visibility.flatIds()),
                visibility.admin() ? null : ActiveStatus.ACTIVE, visibility.admin() ? approval : null,
                presence == null ? null : presence == DomesticStaff.Presence.INSIDE,
                category, Strings.likePattern(q), Pages.of(page, size));
        Lookups lookups = lookups(result.getContent());
        return PageResponse.of(result, s -> toResponse(s, lookups, visibility.visibleFlats()));
    }

    @Transactional(readOnly = true)
    public StaffDtos.StaffResponse get(UUID id) {
        DomesticStaff staff = requireStaff(id);
        Visibility visibility = requireVisible(staff);
        return toResponse(staff, lookups(List.of(staff)), visibility.visibleFlats());
    }

    @Transactional(readOnly = true)
    public PageResponse<StaffDtos.AttendanceResponse> attendanceHistory(UUID staffId, Instant from, Integer page, Integer size) {
        UUID societyId;
        Visibility visibility;
        if (staffId != null) {
            DomesticStaff staff = requireStaff(staffId);
            visibility = requireVisible(staff);
            societyId = staff.getSocietyId();
        } else {
            societyId = access.currentSocietyId();
            visibility = visibility(societyId);
        }
        Page<StaffAttendance> result = attendance.search(societyId, staffId, TimeRanges.orMin(from), visibility.restricted(),
                Ids.orNil(visibility.flatIds()), Pages.of(page, size));
        Set<UUID> userIds = new HashSet<>();
        Set<UUID> gateIds = new HashSet<>();
        result.forEach(a -> {
            userIds.add(a.getCheckedInBy());
            userIds.add(a.getCheckedOutBy());
            gateIds.add(a.getCheckInGateId());
        });
        userIds.remove(null);
        gateIds.remove(null);
        Map<UUID, String> names = users.findAllById(userIds).stream().collect(Collectors.toMap(User::getId, User::displayName));
        Map<UUID, SocietyGate> gateById = gates.findAllById(gateIds).stream()
                .collect(Collectors.toMap(SocietyGate::getId, Function.identity()));
        return PageResponse.of(result, a -> new StaffDtos.AttendanceResponse(a.getId(), a.getStaff().getId(),
                a.getStaff().getName(), a.getStaff().getCategory(), a.getCheckInAt(), a.getCheckOutAt(),
                a.getCheckInGateId() == null || !gateById.containsKey(a.getCheckInGateId()) ? null
                        : gateById.get(a.getCheckInGateId()).toRef(),
                names.get(a.getCheckedInBy()), names.get(a.getCheckedOutBy())));
    }

    // ------------------------------------------------------------ guard actions

    @Transactional
    public StaffDtos.StaffResponse checkIn(UUID id) {
        UserAccess.GuardAccess guard = access.requireOnDutyGuard(GuardPermission.STAFF_ATTENDANCE);
        DomesticStaff staff = lockInSociety(id, guard.societyId());
        // A resident's registration the office has not approved is never let in (it is INACTIVE as well).
        if (staff.getStatus() != ActiveStatus.ACTIVE || !staff.isApproved()) {
            throw new ApiException(ErrorCode.STAFF_INACTIVE);
        }
        if (staff.isInside() || attendance.findOpen(id).isPresent()) {
            throw new ApiException(ErrorCode.STAFF_ALREADY_INSIDE);
        }
        Instant now = clock.instant();
        StaffAttendance record = new StaffAttendance();
        record.setSocietyId(staff.getSocietyId());
        record.setStaff(staff);
        record.setCheckInAt(now);
        record.setCheckInGateId(guard.gateId());
        record.setCheckedInBy(access.currentUserId());
        attendance.save(record);
        staff.setInside(true);
        staff.setLastCheckInAt(now);

        Lookups lookups = lookups(List.of(staff));
        List<UUID> flatIds = lookups.flats().getOrDefault(id, List.of()).stream().map(Refs.FlatRef::id).toList();
        String gateName = gates.findById(guard.gateId()).map(SocietyGate::getName).orElse("the gate");
        if (!flatIds.isEmpty()) {
            notifications.notifyUsers(flatMemberships.findActiveResidentUserIds(flatIds), staff.getSocietyId(),
                    NotificationType.DOMESTIC_HELP_ARRIVAL, staff.getName() + " has arrived",
                    staff.getCategory().label() + " checked in at " + gateName + ".",
                    Notification.ReferenceType.STAFF, staff.getId());
        }
        return toResponse(staff, lookups, null);
    }

    @Transactional
    public StaffDtos.StaffResponse checkOut(UUID id) {
        UserAccess.GuardAccess guard = access.requireOnDutyGuard(GuardPermission.STAFF_ATTENDANCE);
        DomesticStaff staff = lockInSociety(id, guard.societyId());
        StaffAttendance open = attendance.findOpen(id).orElse(null);
        if (!staff.isInside() || open == null) {
            throw new ApiException(ErrorCode.STAFF_NOT_INSIDE);
        }
        close(staff, open, clock.instant(), guard);
        return officeView(staff);
    }

    /**
     * Guard offline mode (V21): a check-out recorded on the gate phone while it had no network, applied when it syncs at the
     * time it happened. Exits never let anyone in, so they are the only gate actions that can wait for the network.
     * Returns the check-out time recorded (never before the check-in), or empty when nobody was inside (the check-out
     * was already recorded: an earlier attempt from the phone may have got through, or another guard recorded it).
     */
    @Transactional
    public Optional<Instant> recordOfflineCheckOut(UUID id, Instant at, UserAccess.GuardAccess guard) {
        DomesticStaff staff = lockInSociety(id, guard.societyId());
        StaffAttendance open = attendance.findOpen(id).orElse(null);
        if (!staff.isInside() || open == null) {
            return Optional.empty();
        }
        close(staff, open, at, guard);
        return Optional.of(open.getCheckOutAt());
    }

    private void close(DomesticStaff staff, StaffAttendance open, Instant at, UserAccess.GuardAccess guard) {
        open.setCheckOutAt(at.isBefore(open.getCheckInAt()) ? open.getCheckInAt() : at);
        open.setCheckOutGateId(guard.gateId());
        open.setCheckedOutBy(access.currentUserId());
        staff.setInside(false);
        staff.setLastCheckOutAt(open.getCheckOutAt());
    }

    // ------------------------------------------------------------------ helpers

    /** {@code flatIds}: a resident's flats (restricted); {@code visibleFlats} is null when every flat may be shown. */
    private record Visibility(boolean admin, boolean restricted, Collection<UUID> flatIds) {
        Collection<UUID> visibleFlats() {
            return restricted ? flatIds : null;
        }
    }

    /** Admins/guards see the whole society; residents only staff assigned to their flats. */
    private Visibility visibility(UUID societyId) {
        if (access.hasPermission(societyId, Permission.STAFF_VIEW)) {
            return new Visibility(true, false, List.of());
        }
        if (access.hasPermission(societyId, Permission.GATE_LOG_VIEW)) {
            return new Visibility(false, false, List.of());
        }
        if (access.hasPermission(societyId, Permission.STAFF_VIEW_OWN)) {
            return new Visibility(false, true, access.access().flatIdsIn(societyId));
        }
        throw new ApiException(ErrorCode.ACCESS_DENIED);
    }

    private Visibility requireVisible(DomesticStaff staff) {
        Visibility visibility = visibility(staff.getSocietyId());
        if (visibility.restricted()
                && (visibility.flatIds().isEmpty() || !assignments.isAssignedToAny(staff.getId(), visibility.flatIds()))) {
            throw new ApiException(ErrorCode.ACCESS_DENIED, "This staff member is not assigned to your flat.");
        }
        return visibility;
    }

    private void replaceAssignments(DomesticStaff staff, List<UUID> flatIds) {
        Set<UUID> wanted = flatIds == null ? Set.of() : new LinkedHashSet<>(flatIds);
        for (UUID flatId : wanted) {
            Flat flat = flats.findById(flatId).orElse(null);
            if (flat == null || !flat.getSocietyId().equals(staff.getSocietyId()) || !flat.isActive()) {
                throw ApiException.field(ErrorCode.INVALID_FLAT, "flatIds", "Select active flats of the same society.");
            }
        }
        Instant now = clock.instant();
        UUID by = access.currentUserId();
        List<StaffFlatAssignment> current = assignments.findActiveForStaff(List.of(staff.getId()));
        Set<UUID> kept = new HashSet<>();
        for (StaffFlatAssignment assignment : current) {
            if (wanted.contains(assignment.getFlat().getId())) {
                kept.add(assignment.getFlat().getId());
            } else {
                assignment.setActive(false);
                assignment.setEndedAt(now);
                assignment.setEndedBy(by);
            }
        }
        assignments.flush();
        for (UUID flatId : wanted) {
            if (!kept.contains(flatId)) {
                StaffFlatAssignment assignment = new StaffFlatAssignment();
                assignment.setSocietyId(staff.getSocietyId());
                assignment.setStaffId(staff.getId());
                assignment.setFlat(flats.getReferenceById(flatId));
                assignment.setAssignedAt(now);
                assignment.setAssignedBy(by);
                assignments.save(assignment);
            }
        }
        assignments.flush();
    }

    private Map<UUID, List<Refs.FlatRef>> activeFlats(List<UUID> staffIds) {
        if (staffIds.isEmpty()) {
            return Map.of();
        }
        return assignments.findActiveForStaff(staffIds).stream()
                .collect(Collectors.groupingBy(StaffFlatAssignment::getStaffId,
                        Collectors.mapping(a -> a.getFlat().toRef(), Collectors.toList())));
    }

    private DomesticStaff requireStaff(UUID id) {
        DomesticStaff staff = staffRepository.findById(id).orElseThrow(() -> new ApiException(ErrorCode.STAFF_NOT_FOUND));
        access.ensureInScope(staff.getSocietyId(), ErrorCode.STAFF_NOT_FOUND);
        return staff;
    }

    /** {@link #requireStaff} with the row locked: decisions and registrations change it. */
    private DomesticStaff lockStaff(UUID id) {
        DomesticStaff staff = staffRepository.findByIdForUpdate(id).orElseThrow(() -> new ApiException(ErrorCode.STAFF_NOT_FOUND));
        access.ensureInScope(staff.getSocietyId(), ErrorCode.STAFF_NOT_FOUND);
        return staff;
    }

    private DomesticStaff lockInSociety(UUID id, UUID societyId) {
        DomesticStaff staff = staffRepository.findByIdForUpdate(id).orElseThrow(() -> new ApiException(ErrorCode.STAFF_NOT_FOUND));
        if (!Objects.equals(staff.getSocietyId(), societyId)) {
            throw new ApiException(ErrorCode.STAFF_NOT_FOUND);
        }
        return staff;
    }

    /** Flats, registering flats and registrants of a page of staff, loaded together. */
    private record Lookups(Map<UUID, List<Refs.FlatRef>> flats, Map<UUID, Refs.FlatRef> registeredFlats,
                           Map<UUID, String> names) {
    }

    private Lookups lookups(Collection<DomesticStaff> staff) {
        Map<UUID, List<Refs.FlatRef>> flatsByStaff = activeFlats(staff.stream().map(DomesticStaff::getId).toList());
        Set<UUID> registeredFlatIds = staff.stream().map(DomesticStaff::getRegisteredFlatId).filter(Objects::nonNull)
                .collect(Collectors.toSet());
        Map<UUID, Refs.FlatRef> registeredFlats = registeredFlatIds.isEmpty() ? Map.of()
                : flats.findAllById(registeredFlatIds).stream().collect(Collectors.toMap(Flat::getId, Flat::toRef));
        Set<UUID> registrants = staff.stream().map(DomesticStaff::getRegisteredBy).filter(Objects::nonNull)
                .collect(Collectors.toSet());
        Map<UUID, String> names = registrants.isEmpty() ? Map.of()
                : users.findAllById(registrants).stream().collect(Collectors.toMap(User::getId, User::displayName));
        return new Lookups(flatsByStaff, registeredFlats, names);
    }

    private StaffDtos.StaffResponse officeView(DomesticStaff staff) {
        return toResponse(staff, lookups(List.of(staff)), null);
    }

    /** What a resident may see: only their own flats, and who registered the person only if it was their flat. */
    private StaffDtos.StaffResponse residentView(DomesticStaff staff) {
        return toResponse(staff, lookups(List.of(staff)), access.access().flatIdsIn(staff.getSocietyId()));
    }

    /** {@code visibleFlats}: the caller's flats (residents) or null for every flat (office, guards). */
    private StaffDtos.StaffResponse toResponse(DomesticStaff s, Lookups lookups, Collection<UUID> visibleFlats) {
        List<Refs.FlatRef> assigned = lookups.flats().getOrDefault(s.getId(), List.of()).stream()
                .filter(f -> visibleFlats == null || visibleFlats.contains(f.id()))
                .collect(Collectors.toCollection(ArrayList::new));
        Refs.FlatRef registeredFlat = s.getRegisteredFlatId() == null ? null : lookups.registeredFlats().get(s.getRegisteredFlatId());
        if (registeredFlat != null && visibleFlats != null && !visibleFlats.contains(registeredFlat.id())) {
            registeredFlat = null;
        }
        String registeredBy = registeredFlat == null ? null : lookups.names().get(s.getRegisteredBy());
        return new StaffDtos.StaffResponse(s.getId(), s.getName(), s.getMobile(), s.getCategory(),
                files.signedUrl(s.getPhotoFileId()), assigned, s.isInside(), s.getLastCheckInAt(), s.getLastCheckOutAt(),
                s.getWorkingSince(), s.getPassNumber(), s.getStatus(), s.getApprovalStatus(), registeredFlat, registeredBy,
                s.getSubmittedAt(), s.getDecidedAt(), s.getApprovalStatus() == Approval.REJECTED ? s.getDecisionNote() : null);
    }
}
