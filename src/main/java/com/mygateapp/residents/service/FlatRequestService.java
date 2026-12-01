package com.mygateapp.residents.service;

import com.mygateapp.audit.service.AuditService;
import com.mygateapp.common.ActiveStatus;
import com.mygateapp.common.MobileNumbers;
import com.mygateapp.common.Strings;
import com.mygateapp.common.dto.Refs;
import com.mygateapp.exception.ApiException;
import com.mygateapp.exception.ErrorCode;
import com.mygateapp.files.entity.StoredFile;
import com.mygateapp.files.service.FileService;
import com.mygateapp.flats.entity.Flat;
import com.mygateapp.flats.repository.FlatRepository;
import com.mygateapp.notifications.enums.NotificationType;
import com.mygateapp.notifications.service.NotificationService;
import com.mygateapp.onboarding.dto.OnboardingDtos;
import com.mygateapp.residents.dto.ResidentDtos;
import com.mygateapp.residents.entity.FlatMembership;
import com.mygateapp.residents.entity.ResidenceDocument;
import com.mygateapp.residents.repository.FlatMembershipRepository;
import com.mygateapp.residents.repository.ResidenceDocumentRepository;
import com.mygateapp.security.AccessService;
import com.mygateapp.security.Role;
import com.mygateapp.society.entity.Society;
import com.mygateapp.society.entity.SocietyMembership;
import com.mygateapp.society.repository.SocietyMembershipRepository;
import com.mygateapp.society.repository.SocietyRepository;
import com.mygateapp.users.entity.User;
import com.mygateapp.users.repository.UserRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

/**
 * "Add Home": a signed-in person asks to join a flat as owner, co-owner, owner's family member or tenant. The request is
 * a PENDING flat membership that the society office approves or rejects from the admin panel
 * ({@code /residents/{id}/approve|reject}). Until then the person has no access to the society.
 */
@Service
public class FlatRequestService {

    static final int MAX_PENDING_REQUESTS = 3;
    static final int MAX_DOCUMENTS = 3;
    /** Rejected requests stay in the list this long so the person can read the reason. */
    static final Duration SHOW_REJECTED_FOR = Duration.ofDays(30);

    private static final Set<FlatMembership.Status> OPEN = Set.of(FlatMembership.Status.PENDING, FlatMembership.Status.ACTIVE);
    private static final Set<FlatMembership.Status> LISTED = Set.of(FlatMembership.Status.PENDING,
            FlatMembership.Status.ACTIVE, FlatMembership.Status.REJECTED);

    private final FlatMembershipRepository flatMemberships;
    private final ResidenceDocumentRepository documents;
    private final FlatRepository flats;
    private final SocietyRepository societies;
    private final SocietyMembershipRepository societyMemberships;
    private final UserRepository users;
    private final ResidentService residents;
    private final FileService files;
    private final NotificationService notifications;
    private final AccessService access;
    private final AuditService audit;
    private final Clock clock;

    public FlatRequestService(FlatMembershipRepository flatMemberships, ResidenceDocumentRepository documents,
                              FlatRepository flats, SocietyRepository societies,
                              SocietyMembershipRepository societyMemberships, UserRepository users,
                              ResidentService residents, FileService files, NotificationService notifications,
                              AccessService access, AuditService audit, Clock clock) {
        this.flatMemberships = flatMemberships;
        this.documents = documents;
        this.flats = flats;
        this.societies = societies;
        this.societyMemberships = societyMemberships;
        this.users = users;
        this.residents = residents;
        this.files = files;
        this.notifications = notifications;
        this.access = access;
        this.audit = audit;
        this.clock = clock;
    }

    @Transactional
    public OnboardingDtos.FlatRequestResponse create(OnboardingDtos.CreateFlatRequest request, List<MultipartFile> attachments) {
        UUID userId = access.currentUserId();
        User user = users.findById(userId).orElseThrow(() -> new ApiException(ErrorCode.USER_NOT_FOUND));
        if (!user.isProfileComplete()) {
            throw ApiException.field("name", "Add your name to your profile before adding a flat.");
        }
        Flat flat = flats.findById(request.flatId()).orElseThrow(() -> new ApiException(ErrorCode.FLAT_NOT_FOUND));
        Society society = societies.findById(flat.getSocietyId()).filter(Society::isActive)
                .orElseThrow(() -> new ApiException(ErrorCode.FLAT_NOT_FOUND));
        if (!flat.isActive() || flat.getTower().getStatus() != ActiveStatus.ACTIVE) {
            throw ApiException.field(ErrorCode.INVALID_FLAT, "flatId", "This flat is not available. Select another one.");
        }
        FlatMembership.Relation relation = request.relation();
        if (!request.occupancyStatus().allowedFor(relation)) {
            throw ApiException.field("occupancyStatus",
                    "Only owners can say the flat is let out or empty. Choose currently residing or moving in.");
        }
        String ownerName = null;
        String ownerMobile = null;
        if (relation.isTenant()) {
            ownerName = Strings.trimToNull(request.ownerName());
            ownerMobile = MobileNumbers.normalizeOptional(request.ownerMobile(), "ownerMobile");
            if (ownerMobile != null && ownerMobile.equals(user.getMobile())) {
                throw ApiException.field("ownerMobile", "Enter the owner's mobile number, not yours.");
            }
        }
        List<MultipartFile> proof = attachments == null ? List.of()
                : attachments.stream().filter(f -> f != null && !f.isEmpty()).toList();
        if (proof.size() > MAX_DOCUMENTS) {
            throw ApiException.field("documents", "Attach at most " + MAX_DOCUMENTS + " files.");
        }
        if (flatMemberships.existsOpen(flat.getId(), userId, OPEN)) {
            throw new ApiException(ErrorCode.RESIDENT_ALREADY_LINKED, "You have already added this flat.");
        }
        if (flatMemberships.countByUserIdAndStatusAndSelfRequestedTrue(userId, FlatMembership.Status.PENDING)
                >= MAX_PENDING_REQUESTS) {
            throw new ApiException(ErrorCode.FLAT_REQUEST_LIMIT);
        }

        Instant now = clock.instant();
        FlatMembership membership = new FlatMembership();
        membership.setSocietyId(society.getId());
        membership.setFlat(flat);
        membership.setUser(user);
        membership.setOccupancy(relation.occupancy());
        membership.setStatus(FlatMembership.Status.PENDING);
        membership.setRelation(relation);
        membership.setOccupancyStatus(request.occupancyStatus());
        membership.setOwnerName(ownerName);
        membership.setOwnerMobile(ownerMobile);
        membership.setSelfRequested(true);
        membership.setRequestedBy(userId);
        membership.setStartDate(LocalDate.now(clock));
        flatMemberships.save(membership);

        ResidenceDocument.Kind kind = ResidenceDocument.Kind.forRelation(relation);
        for (MultipartFile file : proof) {
            StoredFile stored = files.storeDocument(file, StoredFile.Purpose.RESIDENCE_PROOF, society.getId(), userId);
            ResidenceDocument document = new ResidenceDocument();
            document.setMembershipId(membership.getId());
            document.setFileId(stored.getId());
            document.setKind(kind);
            document.setCreatedAt(now);
            documents.save(document);
        }
        residents.syncSocietyMembership(society.getId(), userId);

        String label = flat.toRef().label();
        audit.record(society.getId(), "RESIDENT_REQUESTED", "RESIDENT", membership.getId(),
                user.displayName() + " asked to join " + label + " as " + relation.label(),
                Map.of("flat", label, "relation", relation.name(), "occupancyStatus", request.occupancyStatus().name(),
                        "documents", proof.size()));
        List<UUID> admins = societyMemberships.findBySocietyIdAndRoleAndStatus(society.getId(), Role.SOCIETY_ADMIN,
                SocietyMembership.Status.ACTIVE).stream().map(SocietyMembership::getUserId).toList();
        notifications.notifyUsers(admins, society.getId(), NotificationType.GENERAL, "New resident request",
                adminSummary(user, label, membership, proof.size()), null, null);
        return toResponse(membership, society, residents.documentsOf(membership.getId()));
    }

    /** The caller's flats: approved, waiting for approval, and recently not approved. */
    @Transactional(readOnly = true)
    public List<OnboardingDtos.FlatRequestResponse> mine() {
        UUID userId = access.currentUserId();
        Instant rejectedSince = clock.instant().minus(SHOW_REJECTED_FOR);
        List<FlatMembership> all = flatMemberships.findForUser(userId, LISTED);
        Set<UUID> openFlats = all.stream().filter(m -> m.getStatus() != FlatMembership.Status.REJECTED)
                .map(m -> m.getFlat().getId()).collect(Collectors.toSet());
        Set<UUID> shownRejected = new HashSet<>();
        List<FlatMembership> listed = all.stream()
                .filter(m -> m.getStatus() != FlatMembership.Status.REJECTED
                        || (m.getUpdatedAt() != null && m.getUpdatedAt().isAfter(rejectedSince)
                        && !openFlats.contains(m.getFlat().getId())))
                .sorted(Comparator.comparingInt((FlatMembership m) -> rank(m.getStatus()))
                        .thenComparing(FlatMembership::isPrimary, Comparator.reverseOrder())
                        .thenComparing(FlatMembership::getCreatedAt, Comparator.reverseOrder()))
                // Only the latest rejection of a flat.
                .filter(m -> m.getStatus() != FlatMembership.Status.REJECTED || shownRejected.add(m.getFlat().getId()))
                .toList();
        Map<UUID, Society> societyById = societies.findAllById(listed.stream().map(FlatMembership::getSocietyId)
                        .collect(Collectors.toSet())).stream()
                .collect(Collectors.toMap(Society::getId, Function.identity()));
        List<OnboardingDtos.FlatRequestResponse> result = new ArrayList<>();
        for (FlatMembership m : listed) {
            Society society = societyById.get(m.getSocietyId());
            if (society != null && society.isActive()) {
                result.add(toResponse(m, society, m.isSelfRequested() ? residents.documentsOf(m.getId()) : List.of()));
            }
        }
        return result;
    }

    /** Withdraws a request that is still waiting for approval; its documents are deleted. */
    @Transactional
    public void cancel(UUID id) {
        UUID userId = access.currentUserId();
        FlatMembership membership = flatMemberships.findById(id)
                .filter(m -> m.getUser().getId().equals(userId) && m.isSelfRequested())
                .orElseThrow(() -> new ApiException(ErrorCode.FLAT_REQUEST_NOT_FOUND));
        if (membership.getStatus() != FlatMembership.Status.PENDING) {
            throw new ApiException(ErrorCode.FLAT_REQUEST_NOT_PENDING);
        }
        List<ResidenceDocument> proof = documents.findByMembershipIdOrderByCreatedAt(id);
        documents.deleteAll(proof);
        documents.flush();
        proof.forEach(d -> files.delete(d.getFileId()));
        String label = membership.getFlat().toRef().label();
        UUID societyId = membership.getSocietyId();
        flatMemberships.delete(membership);
        flatMemberships.flush();
        residents.syncSocietyMembership(societyId, userId);
        audit.record(societyId, "RESIDENT_REQUEST_CANCELLED", "RESIDENT", id,
                "Request to join " + label + " withdrawn", Map.of("flat", label));
    }

    private static String adminSummary(User user, String label, FlatMembership m, int documentCount) {
        StringBuilder body = new StringBuilder(user.displayName()).append(" wants to join ").append(label)
                .append(" as ").append(m.getRelation().label().toLowerCase())
                .append(" (").append(m.getOccupancyStatus().label().toLowerCase()).append(").");
        if (m.getOwnerName() != null || m.getOwnerMobile() != null) {
            body.append(" Owner: ")
                    .append(m.getOwnerName() == null ? "name not given" : m.getOwnerName())
                    .append(m.getOwnerMobile() == null ? "" : ", " + m.getOwnerMobile())
                    .append('.');
        }
        if (documentCount > 0) {
            body.append(' ').append(documentCount).append(documentCount == 1 ? " document" : " documents")
                    .append(" attached.");
        }
        return body.toString();
    }

    private static int rank(FlatMembership.Status status) {
        return switch (status) {
            case ACTIVE -> 0;
            case PENDING -> 1;
            default -> 2;
        };
    }

    private static OnboardingDtos.FlatRequestResponse toResponse(FlatMembership m, Society society,
                                                                 List<ResidentDtos.DocumentResponse> docs) {
        Flat flat = m.getFlat();
        return new OnboardingDtos.FlatRequestResponse(m.getId(),
                new Refs.SocietyRef(society.getId(), society.getName(), society.getCity()),
                flat.toRef(), flat.getTower().getName(), m.getRelation(), m.getOccupancy(), m.getOccupancyStatus(),
                m.getStatus(), m.getStatus() == FlatMembership.Status.REJECTED ? m.getEndReason() : null,
                m.getOwnerName(), m.getOwnerMobile(), m.isSelfRequested(), m.isPrimary(),
                m.isSelfRequested() && m.getStatus() == FlatMembership.Status.PENDING,
                docs, m.getCreatedAt(), m.getApprovedAt());
    }
}
