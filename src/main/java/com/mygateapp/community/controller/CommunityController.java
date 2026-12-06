package com.mygateapp.community.controller;

import com.mygateapp.common.dto.PageResponse;
import com.mygateapp.community.dto.CommunityDtos;
import com.mygateapp.community.service.DirectoryService;
import com.mygateapp.community.service.EventService;
import com.mygateapp.community.service.FeedbackService;
import com.mygateapp.community.service.PollService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Resident community features of the Flutter app: directory, polls, events and app feedback; office moderation. */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "Community", description = "Resident directory, polls, events and app feedback")
public class CommunityController {

    private static final String RESIDENT = "hasRole('RESIDENT')";
    /** Residents, and the office moderating polls and events (COMMUNITY_VIEW / COMMUNITY_MODERATE decide in the service). */
    private static final String RESIDENT_OR_OFFICE = "hasAnyRole('RESIDENT','SOCIETY_STAFF','SUPER_ADMIN')";

    private final DirectoryService directory;
    private final PollService polls;
    private final EventService events;
    private final FeedbackService feedback;

    public CommunityController(DirectoryService directory, PollService polls, EventService events, FeedbackService feedback) {
        this.directory = directory;
        this.polls = polls;
        this.events = events;
        this.feedback = feedback;
    }

    // ----------------------------------------------------------------- directory

    @GetMapping("/directory/contacts")
    @PreAuthorize(RESIDENT)
    @Operation(summary = "Society office, guards on duty at their gates, and national emergency numbers")
    public List<CommunityDtos.ContactResponse> contacts() {
        return directory.contacts();
    }

    @GetMapping("/directory/residents")
    @PreAuthorize(RESIDENT)
    @Operation(summary = "Residents of the society by tower and flat; mobile only for residents who opted in")
    public PageResponse<CommunityDtos.DirectoryEntry> residents(@RequestParam(required = false) String q,
                                                               @RequestParam(required = false) Integer page,
                                                               @RequestParam(required = false) Integer size) {
        return directory.residents(q, page, size);
    }

    @GetMapping("/directory/me")
    @PreAuthorize(RESIDENT)
    public CommunityDtos.DirectoryListing myListing() {
        return directory.myListing();
    }

    @PutMapping("/directory/me")
    @PreAuthorize(RESIDENT)
    @Operation(summary = "Show or hide the caller's mobile number to other residents")
    public CommunityDtos.DirectoryListing updateMyListing(@Valid @RequestBody CommunityDtos.DirectoryListing request) {
        return directory.updateMyListing(request);
    }

    // --------------------------------------------------------------------- polls

    @GetMapping("/polls")
    @PreAuthorize(RESIDENT_OR_OFFICE)
    @Operation(summary = "OPEN (closing soonest first, default) or CLOSED (most recent first). myOptionId is the caller's vote")
    public PageResponse<CommunityDtos.PollResponse> polls(@RequestParam(required = false) CommunityDtos.PollScope scope,
                                                          @RequestParam(required = false) Integer page,
                                                          @RequestParam(required = false) Integer size) {
        return polls.list(scope, page, size);
    }

    @GetMapping("/polls/{id}")
    @PreAuthorize(RESIDENT_OR_OFFICE)
    public CommunityDtos.PollResponse poll(@PathVariable UUID id) {
        return polls.get(id);
    }

    @PostMapping("/polls")
    @PreAuthorize(RESIDENT)
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Start a poll: 2-5 distinct options, closes 1 hour to 30 days ahead. Tells the society (POLL)")
    public CommunityDtos.PollResponse createPoll(@Valid @RequestBody CommunityDtos.CreatePollRequest request) {
        return polls.create(request);
    }

    @PostMapping("/polls/{id}/vote")
    @PreAuthorize(RESIDENT)
    @Operation(summary = "Cast or change the caller's vote while the poll is open (409 when closed)")
    public CommunityDtos.PollResponse vote(@PathVariable UUID id, @Valid @RequestBody CommunityDtos.VoteRequest request) {
        return polls.vote(id, request);
    }

    @PostMapping("/polls/{id}/close")
    @PreAuthorize(RESIDENT_OR_OFFICE)
    @Operation(summary = "The creator, or the office (COMMUNITY_MODERATE): close the poll early")
    public CommunityDtos.PollResponse closePoll(@PathVariable UUID id) {
        return polls.close(id);
    }

    // -------------------------------------------------------------------- events

    @GetMapping("/events")
    @PreAuthorize(RESIDENT_OR_OFFICE)
    @Operation(summary = "UPCOMING (not ended, soonest first, default) or PAST (most recent first)")
    public PageResponse<CommunityDtos.EventResponse> events(@RequestParam(required = false) CommunityDtos.EventScope scope,
                                                            @RequestParam(required = false) Integer page,
                                                            @RequestParam(required = false) Integer size) {
        return events.list(scope, page, size);
    }

    @GetMapping("/events/{id}")
    @PreAuthorize(RESIDENT_OR_OFFICE)
    public CommunityDtos.EventResponse event(@PathVariable UUID id) {
        return events.get(id);
    }

    @PostMapping("/events")
    @PreAuthorize(RESIDENT)
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Announce an event; the organizer is marked as going. Tells the society (EVENT)")
    public CommunityDtos.EventResponse createEvent(@Valid @RequestBody CommunityDtos.CreateEventRequest request) {
        return events.create(request);
    }

    @PutMapping("/events/{id}/rsvp")
    @PreAuthorize(RESIDENT)
    @Operation(summary = "Set the caller's head count (0-10, 0 withdraws). 409 when cancelled or over")
    public CommunityDtos.EventResponse rsvp(@PathVariable UUID id, @Valid @RequestBody CommunityDtos.RsvpRequest request) {
        return events.rsvp(id, request);
    }

    @PostMapping("/events/{id}/cancel")
    @PreAuthorize(RESIDENT_OR_OFFICE)
    @Operation(summary = "The organizer, or the office (COMMUNITY_MODERATE, reason required): cancel the event and tell "
            + "everyone who RSVP'd (EVENT)")
    public CommunityDtos.EventResponse cancelEvent(@PathVariable UUID id,
                                                   @Valid @RequestBody(required = false) CommunityDtos.CancelEventRequest request) {
        return events.cancel(id, request);
    }

    // ------------------------------------------------------------------ feedback

    @PostMapping("/feedback")
    @PreAuthorize("isAuthenticated()")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Feedback about the app for the app team (not the society office)")
    public CommunityDtos.FeedbackResponse feedback(@Valid @RequestBody CommunityDtos.FeedbackRequest request) {
        return feedback.send(request);
    }
}
