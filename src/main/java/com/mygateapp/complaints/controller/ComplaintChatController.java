package com.mygateapp.complaints.controller;

import com.mygateapp.complaints.dto.ComplaintChatDtos;
import com.mygateapp.complaints.service.ComplaintChatService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/** The complaint help-desk chat between the complaint's flat and the society office (Part 2 §17, V24). */
@RestController
@RequestMapping("/api/v1/complaints")
@Tag(name = "Complaint chat", description = "Messages between a complaint's flat and the society office: text, images "
        + "and PDFs, read marks and unread counts. Poll with after=<lastNumber> while the conversation is open.")
@PreAuthorize("hasAnyRole('RESIDENT','SOCIETY_STAFF','SUPER_ADMIN')")
public class ComplaintChatController {

    private final ComplaintChatService chat;

    public ComplaintChatController(ComplaintChatService chat) {
        this.chat = chat;
    }

    @GetMapping("/{id}/messages")
    @Operation(summary = "The conversation, oldest first: the newest messages, those before 'before' (reading back) or "
            + "those after 'after' (new ones since the last poll). Residents of the flat and staff who see complaints.")
    public ComplaintChatDtos.ChatPage messages(@PathVariable UUID id,
                                               @RequestParam(required = false) Integer before,
                                               @RequestParam(required = false) Integer after,
                                               @RequestParam(required = false) Integer size) {
        return chat.messages(id, before, after, size);
    }

    @PostMapping(path = "/{id}/messages", consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Send a text message. Residents of the flat, and staff who may reply (COMPLAINT_EDIT), who may "
            + "also write internal notes. A closed complaint takes internal notes only.")
    public ComplaintChatDtos.MessageResponse send(@PathVariable UUID id,
                                                  @Valid @RequestBody ComplaintChatDtos.MessageRequest request) {
        return chat.send(id, request, List.of());
    }

    @PostMapping(path = "/{id}/messages", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Send a message with files: multipart part 'data' (JSON, the text may be empty) and up to 3 "
            + "'files' parts (JPEG, PNG, WebP or PDF, 5 MB each)")
    public ComplaintChatDtos.MessageResponse sendWithFiles(@PathVariable UUID id,
                                                           @Valid @RequestPart("data") ComplaintChatDtos.MessageRequest request,
                                                           @RequestPart(value = "files", required = false) List<MultipartFile> files) {
        return chat.send(id, request, files);
    }

    @PostMapping("/{id}/messages/read")
    @Operation(summary = "Mark the conversation read up to a message number (a read position never moves back)")
    public ComplaintChatDtos.ReadState markRead(@PathVariable UUID id,
                                                @Valid @RequestBody ComplaintChatDtos.ReadRequest request) {
        return chat.markRead(id, request);
    }

    @GetMapping("/unread")
    @Operation(summary = "Unread chat messages in the complaints of the caller's flats (for the app's badge)")
    public ComplaintChatDtos.UnreadSummary unread() {
        return chat.unreadSummary();
    }
}
