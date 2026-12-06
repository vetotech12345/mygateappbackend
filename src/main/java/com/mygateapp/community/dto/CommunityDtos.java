package com.mygateapp.community.dto;

import com.mygateapp.common.dto.Refs;
import com.mygateapp.community.entity.SocietyEvent;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Feedback, directory, polls and events. Shapes match the Flutter DTOs (see {@code docs/API_INTEGRATION.md}). */
public final class CommunityDtos {

    private CommunityDtos() {
    }

    // ------------------------------------------------------------------ feedback

    public record FeedbackRequest(
            @NotBlank(message = "Write your feedback")
            @Size(min = 10, max = 1000, message = "Feedback must be 10-1000 characters") String message,
            @Schema(example = "1.0.0") @Size(max = 20) String appVersion,
            @Schema(example = "ANDROID") @Size(max = 20) String platform) {
    }

    public record FeedbackResponse(UUID id, Instant createdAt) {
    }

    // ----------------------------------------------------------------- directory

    public enum ContactCategory { SECURITY, EMERGENCY, OFFICE, COMMITTEE }

    /** {@code id} is a string: society contacts and national emergency numbers share the list. */
    public record ContactResponse(String id, String name, String role, String phone, ContactCategory category) {
    }

    /** {@code mobile} is null unless that resident chose to show it. */
    public record DirectoryEntry(UUID userId, String name, Refs.FlatRef flat, String mobile) {
    }

    public record DirectoryListing(@NotNull(message = "showMobile is required") Boolean showMobile) {
    }

    // --------------------------------------------------------------------- polls

    public enum PollScope { OPEN, CLOSED }

    public record CreatePollRequest(
            @NotBlank(message = "Ask a question") String question,
            @NotNull(message = "Add the options") List<String> options,
            @NotNull(message = "Choose when the poll closes") Instant closesAt) {
    }

    public record VoteRequest(@NotNull(message = "Choose an option") UUID optionId) {
    }

    public record PollOptionResponse(UUID id, String text, long votes) {
    }

    public record PollResponse(
            UUID id,
            String question,
            List<PollOptionResponse> options,
            Refs.UserRef createdBy,
            Instant createdAt,
            Instant closesAt,
            Instant closedEarlyAt,
            /** Who closed it early: the creator or someone from the office. */
            Refs.UserRef closedEarlyBy,
            UUID myOptionId) {
    }

    // -------------------------------------------------------------------- events

    public enum EventScope { UPCOMING, PAST }

    public record CreateEventRequest(
            @NotBlank(message = "Add a title") String title,
            @Size(max = 1000, message = "Description can be at most 1000 characters") String description,
            @NotNull(message = "Choose a category") SocietyEvent.Category category,
            @NotBlank(message = "Add the venue") String venue,
            @NotNull(message = "Choose the start time") Instant startsAt,
            @NotNull(message = "Choose the end time") Instant endsAt) {
    }

    public record RsvpRequest(
            @NotNull(message = "people is required") @Min(value = 0, message = "people must be 0-10")
            @Max(value = 10, message = "people must be 0-10") Integer people) {
    }

    /** Office cancel: a reason for residents is required. The organizer may give one. */
    public record CancelEventRequest(@Size(max = 200, message = "Keep the reason under 200 characters") String reason) {
    }

    /**
     * {@code myPeople} is the caller's head count, null when not going. {@code goingCount} counts people,
     * {@code rsvpCount} households.
     */
    public record EventResponse(
            UUID id,
            String title,
            String description,
            SocietyEvent.Category category,
            String venue,
            Instant startsAt,
            Instant endsAt,
            Refs.UserRef organizer,
            Instant createdAt,
            boolean cancelled,
            long goingCount,
            long rsvpCount,
            Instant cancelledAt,
            Refs.UserRef cancelledBy,
            String cancellationReason,
            Integer myPeople) {
    }
}
