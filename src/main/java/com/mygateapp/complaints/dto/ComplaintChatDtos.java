package com.mygateapp.complaints.dto;

import com.mygateapp.common.dto.Refs;
import com.mygateapp.complaints.entity.Complaint;
import com.mygateapp.complaints.entity.ComplaintComment;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** The complaint help-desk chat (Part 2 §17, V24). */
public final class ComplaintChatDtos {

    private ComplaintChatDtos() {
    }

    @Schema(description = "A message: text, attachments (multipart parts 'files', at most 3 images or PDFs) or both")
    public record MessageRequest(
            @Schema(example = "The plumber has not come yet.")
            @Size(max = 1000, message = "A message can have at most 1000 characters") String body,
            @Schema(description = "Society office only: a note the residents never see") Boolean internal,
            @Schema(description = "A new random id from the app for each message. Sending the same id again returns "
                    + "the message already stored instead of a second copy.") UUID clientId) {
    }

    public record ReadRequest(
            @Schema(description = "The number of the newest message the person has seen")
            @NotNull(message = "upTo is required") @Min(value = 0, message = "upTo cannot be negative") Integer upTo) {
    }

    @Schema(description = "A file sent in the chat. The URL is signed and works for a limited time (1 hour by default).")
    public record AttachmentResponse(UUID id, String url, String contentType, String name, long sizeBytes) {
    }

    public record MessageResponse(
            UUID id,
            @Schema(description = "1, 2, 3 ... in the complaint's conversation; numbers of office notes the caller "
                    + "may not see are skipped") int number,
            ComplaintComment.Side side,
            Refs.UserRef author,
            String body,
            boolean internal,
            List<AttachmentResponse> attachments,
            Instant createdAt,
            @Schema(description = "Written by the caller") boolean mine,
            UUID clientId) {
    }

    @Schema(description = "How far the conversation has been read, as message numbers (0 = nothing): by the caller, "
            + "by the society office (anyone of it) and by the flat's residents (anyone but the caller)")
    public record ReadState(int mine, int office, int residents) {
    }

    public record ChatPage(
            @Schema(description = "Oldest first") List<MessageResponse> messages,
            @Schema(description = "Older messages exist (when reading back), or newer ones (when reading forward with "
                    + "'after')") boolean hasMore,
            @Schema(description = "The newest message number the caller may see; poll with after=lastNumber")
            int lastNumber,
            ReadState read,
            @Schema(description = "Messages the caller has not read yet (written by others)") int unread,
            @Schema(description = "The side the caller talks for in this complaint") ComplaintComment.Side side,
            @Schema(description = "The caller may send a message now") boolean canSend,
            Complaint.Status status) {
    }

    public record UnreadSummary(
            @Schema(description = "Unread messages in the complaints of the caller's flats") long messages,
            @Schema(description = "Complaints with unread messages") long complaints) {
    }
}
