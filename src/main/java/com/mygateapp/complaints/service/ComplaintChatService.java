package com.mygateapp.complaints.service;

import com.mygateapp.common.dto.Refs;
import com.mygateapp.complaints.dto.ComplaintChatDtos;
import com.mygateapp.complaints.entity.Complaint;
import com.mygateapp.complaints.entity.ComplaintComment;
import com.mygateapp.complaints.repository.ComplaintCommentRepository;
import com.mygateapp.complaints.repository.ComplaintRepository;
import com.mygateapp.exception.ApiException;
import com.mygateapp.exception.ErrorCode;
import com.mygateapp.files.entity.StoredFile;
import com.mygateapp.files.service.FileService;
import com.mygateapp.notifications.entity.Notification;
import com.mygateapp.notifications.enums.NotificationType;
import com.mygateapp.notifications.service.NotificationService;
import com.mygateapp.residents.repository.FlatMembershipRepository;
import com.mygateapp.security.AccessService;
import com.mygateapp.security.Permission;
import com.mygateapp.users.entity.User;
import com.mygateapp.users.repository.UserRepository;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

/**
 * The complaint help-desk chat (Part 2 §17, V24): the conversation between the complaint's flat and the society office.
 *
 * <p>Who takes part: the flat's residents, who always talk for the flat (also when they hold an office role), and
 * the office: everyone who sees the society's complaints may read, those who may reply ({@code COMPLAINT_EDIT}) may
 * write and add internal notes, which residents never see. Once a complaint is closed only internal notes are added.
 *
 * <p>Messages are numbered within their complaint while the complaint row is locked, so numbers follow the commit
 * order and the app can poll with {@code after=<last number>} without missing one. Each participant's read position
 * gives unread counts and the "seen" marks.
 */
@Service
public class ComplaintChatService {

    static final int MAX_ATTACHMENTS = 3;
    static final int DEFAULT_PAGE = 30;
    static final int MAX_PAGE = 100;
    private static final int PREVIEW_LENGTH = 200;
    private static final UUID NONE = new UUID(0, 0);

    private final ComplaintRepository complaints;
    private final ComplaintCommentRepository comments;
    private final UserRepository users;
    private final FlatMembershipRepository flatMemberships;
    private final FileService files;
    private final NotificationService notifications;
    private final AccessService access;
    private final NamedParameterJdbcTemplate jdbc;
    private final Clock clock;

    public ComplaintChatService(ComplaintRepository complaints, ComplaintCommentRepository comments, UserRepository users,
                                FlatMembershipRepository flatMemberships, FileService files,
                                NotificationService notifications, AccessService access, NamedParameterJdbcTemplate jdbc,
                                Clock clock) {
        this.complaints = complaints;
        this.comments = comments;
        this.users = users;
        this.flatMemberships = flatMemberships;
        this.files = files;
        this.notifications = notifications;
        this.access = access;
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /** The caller in one complaint's conversation. */
    record Participant(UUID userId, ComplaintComment.Side side, boolean canWrite) {

        boolean office() {
            return side == ComplaintComment.Side.OFFICE;
        }
    }

    // ------------------------------------------------------------------ reading

    /**
     * A page of the conversation, oldest first: the newest messages (no cursor), the ones before {@code before}
     * (reading back) or the ones after {@code after} (polling for new ones).
     */
    @Transactional(readOnly = true)
    public ComplaintChatDtos.ChatPage messages(UUID complaintId, Integer before, Integer after, Integer size) {
        if (before != null && after != null) {
            throw ApiException.field("after", "Ask for older messages (before) or newer ones (after), not both");
        }
        if (before != null && before < 1) {
            throw ApiException.field("before", "before must be 1 or more");
        }
        if (after != null && after < 0) {
            throw ApiException.field("after", "after cannot be negative");
        }
        Complaint complaint = complaints.findById(complaintId)
                .orElseThrow(() -> new ApiException(ErrorCode.COMPLAINT_NOT_FOUND));
        Participant me = participant(complaint);
        int limit = size == null ? DEFAULT_PAGE : Math.clamp(size, 1, MAX_PAGE);
        List<ComplaintComment> page;
        boolean hasMore;
        if (after != null) {
            page = comments.findAfter(complaint.getId(), after, me.office(), PageRequest.of(0, limit + 1));
            hasMore = page.size() > limit;
            page = hasMore ? page.subList(0, limit) : page;
        } else {
            List<ComplaintComment> newestFirst = comments.findBefore(complaint.getId(),
                    before == null ? Integer.MAX_VALUE : before, me.office(), PageRequest.of(0, limit + 1));
            hasMore = newestFirst.size() > limit;
            page = new ArrayList<>(hasMore ? newestFirst.subList(0, limit) : newestFirst);
            Collections.reverse(page);
        }
        Map<UUID, List<ComplaintChatDtos.AttachmentResponse>> attached = attachments(page);
        int last = comments.lastNumber(complaint.getId(), me.office());
        ComplaintChatDtos.ReadState read = readState(complaint.getId(), me, last);
        return new ComplaintChatDtos.ChatPage(
                page.stream().map(m -> toResponse(m, me, attached.getOrDefault(m.getId(), List.of()))).toList(),
                hasMore, last, read, unread(complaint.getId(), me, read.mine()), me.side(), canSend(complaint, me),
                complaint.getStatus());
    }

    /** Unread messages in the complaints of the caller's flats in the current society (the app's badge). */
    @Transactional(readOnly = true)
    public ComplaintChatDtos.UnreadSummary unreadSummary() {
        UUID societyId = access.currentSocietyId();
        Set<UUID> flatIds = access.access().flatIdsIn(societyId);
        if (flatIds.isEmpty()) {
            return new ComplaintChatDtos.UnreadSummary(0, 0);
        }
        return jdbc.queryForObject("""
                SELECT count(*) AS messages, count(DISTINCT c.complaint_id) AS complaints
                FROM complaint_comments c
                JOIN complaints k ON k.id = c.complaint_id
                LEFT JOIN complaint_chat_reads r ON r.complaint_id = c.complaint_id AND r.user_id = :me
                WHERE k.society_id = :society AND k.flat_id IN (:flats) AND NOT c.internal AND c.author_id <> :me
                  AND c.message_no > COALESCE(r.read_no, 0)
                """, Map.of("me", access.currentUserId(), "society", societyId, "flats", flatIds),
                (rs, row) -> new ComplaintChatDtos.UnreadSummary(rs.getLong("messages"), rs.getLong("complaints")));
    }

    /**
     * Unread messages per complaint for the caller, who reads each one as the side they talk for in it: a complaint
     * of their own flat as a resident (no internal notes), any other as the office.
     */
    @Transactional(readOnly = true)
    public Map<UUID, Integer> unreadCounts(Collection<Complaint> list) {
        if (list.isEmpty()) {
            return Map.of();
        }
        List<UUID> ids = new ArrayList<>();
        List<UUID> asOffice = new ArrayList<>(List.of(NONE));
        for (Complaint complaint : list) {
            ids.add(complaint.getId());
            if (!access.isResidentOf(complaint.getFlat().getId())) {
                asOffice.add(complaint.getId());
            }
        }
        Map<UUID, Integer> counts = new HashMap<>();
        jdbc.query("""
                SELECT c.complaint_id, count(*) AS unread
                FROM complaint_comments c
                LEFT JOIN complaint_chat_reads r ON r.complaint_id = c.complaint_id AND r.user_id = :me
                WHERE c.complaint_id IN (:ids) AND c.author_id <> :me AND c.message_no > COALESCE(r.read_no, 0)
                  AND (NOT c.internal OR c.complaint_id IN (:office))
                GROUP BY c.complaint_id
                """, Map.of("me", access.currentUserId(), "ids", ids, "office", asOffice),
                rs -> {
                    counts.put(rs.getObject("complaint_id", UUID.class), rs.getInt("unread"));
                });
        return counts;
    }

    // ------------------------------------------------------------------ writing

    @Transactional
    public ComplaintChatDtos.MessageResponse send(UUID complaintId, ComplaintChatDtos.MessageRequest request,
                                                  List<MultipartFile> uploads) {
        // The lock gives the next message number and keeps the numbers in commit order.
        Complaint complaint = complaints.findByIdForUpdate(complaintId)
                .orElseThrow(() -> new ApiException(ErrorCode.COMPLAINT_NOT_FOUND));
        Participant me = participant(complaint);
        if (request.clientId() != null) {
            Optional<ComplaintComment> sent = comments.findByComplaintIdAndAuthorIdAndClientId(complaint.getId(),
                    me.userId(), request.clientId());
            if (sent.isPresent()) {
                return toResponse(sent.get(), me, attachments(List.of(sent.get())).getOrDefault(sent.get().getId(), List.of()));
            }
        }
        boolean internal = Boolean.TRUE.equals(request.internal());
        if (internal && !me.office()) {
            throw new ApiException(ErrorCode.ACCESS_DENIED, "Only the society office can write internal notes.");
        }
        if (!me.canWrite()) {
            throw new ApiException(ErrorCode.ACCESS_DENIED, "You can read this conversation but not reply to it.");
        }
        if (!internal && complaint.getStatus() == Complaint.Status.CLOSED) {
            throw new ApiException(ErrorCode.COMPLAINT_CLOSED);
        }
        List<MultipartFile> parts = uploads == null ? List.of()
                : uploads.stream().filter(file -> file != null && !file.isEmpty()).toList();
        if (parts.size() > MAX_ATTACHMENTS) {
            throw ApiException.field("files", "Attach at most " + MAX_ATTACHMENTS + " files to a message");
        }
        String body = request.body() == null ? "" : request.body().strip();
        if (body.isEmpty() && parts.isEmpty()) {
            throw ApiException.field("body", "Write a message or attach a file");
        }
        User author = users.findById(me.userId()).orElseThrow(() -> new ApiException(ErrorCode.UNAUTHORIZED));
        List<UUID> fileIds = parts.stream()
                .map(file -> files.storeDocument(file, StoredFile.Purpose.COMPLAINT_ATTACHMENT, complaint.getSocietyId(),
                        author.getId()).getId())
                .toList();
        ComplaintComment message = append(complaint, author, me.side(), body, internal, request.clientId(), fileIds);
        // Whoever writes has read the conversation up to their own message.
        markRead(complaint.getId(), me.userId(), me.side(), message.getMessageNo());
        notifyOtherSide(complaint, message, fileIds.size());
        return toResponse(message, me, attachments(List.of(message)).getOrDefault(message.getId(), List.of()));
    }

    /** Records that the caller has seen the conversation up to message {@code upTo} (never moves back). */
    @Transactional
    public ComplaintChatDtos.ReadState markRead(UUID complaintId, ComplaintChatDtos.ReadRequest request) {
        Complaint complaint = complaints.findById(complaintId)
                .orElseThrow(() -> new ApiException(ErrorCode.COMPLAINT_NOT_FOUND));
        Participant me = participant(complaint);
        int last = comments.lastNumber(complaint.getId(), me.office());
        markRead(complaint.getId(), me.userId(), me.side(), Math.min(request.upTo(), last));
        return readState(complaint.getId(), me, last);
    }

    /**
     * Adds a message to the conversation. The caller holds the complaint's row lock (numbering) and has checked that
     * the author may write.
     */
    ComplaintComment append(Complaint complaint, User author, ComplaintComment.Side side, String body, boolean internal,
                            UUID clientId, List<UUID> fileIds) {
        ComplaintComment message = new ComplaintComment();
        message.setComplaintId(complaint.getId());
        message.setMessageNo(comments.lastNumber(complaint.getId(), true) + 1);
        message.setAuthorId(author.getId());
        message.setAuthorName(author.displayName());
        message.setAuthorSide(side);
        message.setBody(body);
        message.setInternal(internal);
        message.setClientId(clientId);
        message.setCreatedAt(clock.instant());
        comments.saveAndFlush(message);
        for (int i = 0; i < fileIds.size(); i++) {
            jdbc.update("""
                    INSERT INTO complaint_comment_attachments (comment_id, file_id, position)
                    VALUES (:message, :file, :position)""",
                    Map.of("message", message.getId(), "file", fileIds.get(i), "position", i));
        }
        return message;
    }

    void markRead(UUID complaintId, UUID userId, ComplaintComment.Side side, int upTo) {
        jdbc.update("""
                INSERT INTO complaint_chat_reads (complaint_id, user_id, side, read_no, read_at)
                VALUES (:complaint, :user, :side, :upTo, :now)
                ON CONFLICT (complaint_id, user_id) DO UPDATE
                SET side = EXCLUDED.side,
                    read_at = CASE WHEN EXCLUDED.read_no > complaint_chat_reads.read_no THEN EXCLUDED.read_at
                                   ELSE complaint_chat_reads.read_at END,
                    read_no = GREATEST(complaint_chat_reads.read_no, EXCLUDED.read_no)
                """, Map.of("complaint", complaintId, "user", userId, "side", side.name(), "upTo", Math.max(upTo, 0),
                "now", OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC)));
    }

    /** Attachments of the given messages, in their order, with fresh signed links. */
    Map<UUID, List<ComplaintChatDtos.AttachmentResponse>> attachments(Collection<ComplaintComment> messages) {
        if (messages.isEmpty()) {
            return Map.of();
        }
        Map<UUID, List<ComplaintChatDtos.AttachmentResponse>> byMessage = new HashMap<>();
        jdbc.query("""
                SELECT a.comment_id, f.id, f.content_type, f.original_name, f.size_bytes
                FROM complaint_comment_attachments a
                JOIN stored_files f ON f.id = a.file_id
                WHERE a.comment_id IN (:ids)
                ORDER BY a.comment_id, a.position
                """, Map.of("ids", messages.stream().map(ComplaintComment::getId).toList()), rs -> {
                    UUID fileId = rs.getObject("id", UUID.class);
                    byMessage.computeIfAbsent(rs.getObject("comment_id", UUID.class), id -> new ArrayList<>())
                            .add(new ComplaintChatDtos.AttachmentResponse(fileId, files.signedUrl(fileId),
                                    rs.getString("content_type"), rs.getString("original_name"), rs.getLong("size_bytes")));
                });
        return byMessage;
    }

    // ------------------------------------------------------------------ helpers

    /**
     * The side the caller talks for in this complaint. A resident of the complaint's flat talks for the flat; anyone
     * else needs to see the society's complaints and talks for the office.
     */
    Participant participant(Complaint complaint) {
        access.ensureInScope(complaint.getSocietyId(), ErrorCode.COMPLAINT_NOT_FOUND);
        UUID me = access.currentUserId();
        UUID flatId = complaint.getFlat().getId();
        boolean office = access.hasPermission(complaint.getSocietyId(), Permission.COMPLAINT_VIEW);
        if (access.isResidentOf(flatId)) {
            try {
                access.requireResidentFlat(flatId, Permission.COMPLAINT_VIEW_OWN);
                return new Participant(me, ComplaintComment.Side.RESIDENT, true);
            } catch (ApiException notAsResident) {
                if (!office) {
                    throw notAsResident;
                }
            }
        }
        if (office) {
            return new Participant(me, ComplaintComment.Side.OFFICE,
                    access.hasPermission(complaint.getSocietyId(), Permission.COMPLAINT_EDIT));
        }
        throw new ApiException(ErrorCode.ACCESS_DENIED, "This complaint belongs to another flat.");
    }

    private static boolean canSend(Complaint complaint, Participant me) {
        return me.canWrite() && complaint.getStatus() != Complaint.Status.CLOSED;
    }

    /**
     * How far each side has read. Residents are not shown how far the office has read into notes they cannot see.
     */
    private ComplaintChatDtos.ReadState readState(UUID complaintId, Participant me, int lastVisible) {
        int[] read = new int[3];
        jdbc.query("SELECT user_id, side, read_no FROM complaint_chat_reads WHERE complaint_id = :complaint",
                Map.of("complaint", complaintId), rs -> {
                    int position = rs.getInt("read_no");
                    int slot = me.userId().equals(rs.getObject("user_id", UUID.class)) ? 0
                            : "OFFICE".equals(rs.getString("side")) ? 1 : 2;
                    read[slot] = Math.max(read[slot], position);
                });
        return new ComplaintChatDtos.ReadState(Math.min(read[0], lastVisible), Math.min(read[1], lastVisible),
                Math.min(read[2], lastVisible));
    }

    private int unread(UUID complaintId, Participant me, int readUpTo) {
        Integer count = jdbc.queryForObject("""
                SELECT count(*) FROM complaint_comments
                WHERE complaint_id = :complaint AND message_no > :read AND author_id <> :me AND (:office OR NOT internal)
                """, Map.of("complaint", complaintId, "read", readUpTo, "me", me.userId(), "office", me.office()),
                Integer.class);
        return count == null ? 0 : count;
    }

    private ComplaintChatDtos.MessageResponse toResponse(ComplaintComment message, Participant me,
                                                         List<ComplaintChatDtos.AttachmentResponse> attachments) {
        boolean mine = message.getAuthorId().equals(me.userId());
        return new ComplaintChatDtos.MessageResponse(message.getId(), message.getMessageNo(), message.getAuthorSide(),
                new Refs.UserRef(message.getAuthorId(), message.getAuthorName()), message.getBody(), message.isInternal(),
                attachments, message.getCreatedAt(), mine, mine ? message.getClientId() : null);
    }

    /**
     * Tells the other side. A resident's message goes to the person the complaint is assigned to (while they may
     * still reply), otherwise to everyone who handles complaints; an office message goes to the flat's residents and
     * opens the chat in the app. Internal notes are not announced.
     */
    private void notifyOtherSide(Complaint complaint, ComplaintComment message, int fileCount) {
        if (message.isInternal()) {
            return;
        }
        String text = preview(message.getBody(), fileCount);
        String ticket = complaint.getTicketNumber();
        if (message.getAuthorSide() == ComplaintComment.Side.RESIDENT) {
            List<UUID> office = officeRecipients(complaint).stream()
                    .filter(id -> !id.equals(message.getAuthorId())).toList();
            notifications.notifyUsers(office, complaint.getSocietyId(), NotificationType.GENERAL,
                    "New message on " + ticket,
                    message.getAuthorName() + " (" + complaint.getFlat().toRef().label() + "): " + text,
                    Notification.ReferenceType.COMPLAINT, complaint.getId());
        } else {
            notifyResidents(complaint, message.getAuthorId(), "New message on " + ticket + " from the society office", text);
        }
    }

    /** An office message for the flat's residents; opens the complaint's chat in the app. */
    void notifyResidents(Complaint complaint, UUID authorId, String title, String text) {
        List<UUID> residents = flatMemberships.findActiveResidentUserIds(List.of(complaint.getFlat().getId())).stream()
                .filter(id -> !id.equals(authorId)).toList();
        notifications.notifyUsers(residents, complaint.getSocietyId(), NotificationType.COMPLAINT_UPDATE, title, text,
                Notification.ReferenceType.COMPLAINT_CHAT, complaint.getId());
    }

    private List<UUID> officeRecipients(Complaint complaint) {
        User assignee = complaint.getAssignedTo();
        if (assignee != null
                && access.userIdsWithPermission(complaint.getSocietyId(), Permission.COMPLAINT_EDIT).contains(assignee.getId())) {
            return List.of(assignee.getId());
        }
        return access.userIdsWithAnyPermission(complaint.getSocietyId(), Permission.COMPLAINT_EDIT, Permission.COMPLAINT_ASSIGN);
    }

    static String preview(String body, int fileCount) {
        if (!body.isEmpty()) {
            return body.length() <= PREVIEW_LENGTH ? body : body.substring(0, PREVIEW_LENGTH - 1) + "…";
        }
        return fileCount == 1 ? "Sent a file" : "Sent " + fileCount + " files";
    }
}
