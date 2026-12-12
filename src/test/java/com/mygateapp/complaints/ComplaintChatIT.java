package com.mygateapp.complaints;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.mygateapp.society.entity.SocietyMembership;
import com.mygateapp.support.IntegrationTest;
import com.mygateapp.support.World;
import com.mygateapp.users.enums.UserStatus;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;

/**
 * The complaint help-desk chat (Part 2 §17, V24): the flat and the society office talk in a numbered conversation
 * with files, read marks and unread counts; internal notes stay with the office; nobody else takes part.
 */
class ComplaintChatIT extends IntegrationTest {

    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n', 0, 0, 0, 13, 'I', 'H', 'D', 'R'};
    private static final byte[] PDF = "%PDF-1.4\n% plumber's bill\n".getBytes(StandardCharsets.US_ASCII);

    World w;
    String complaintId;

    @BeforeEach
    void setUp() throws Exception {
        w = worlds().build("Chat Society");
        complaintId = raise(w, w.resident101Token(), w.flat101());
    }

    private String raise(World world, String token, UUID flat) throws Exception {
        return sendOk("POST", "/api/v1/complaints", Map.of("category", "PLUMBING", "title", "Kitchen tap leaking",
                "description", "The kitchen tap has been leaking since the morning.", "flatId", flat), token)
                .get("id").asString();
    }

    private String chat(String id) {
        return "/api/v1/complaints/" + id + "/messages";
    }

    private JsonNode say(String token, String text) throws Exception {
        return sendOk("POST", chat(complaintId), Map.of("body", text, "clientId", UUID.randomUUID()), token);
    }

    private JsonNode page(String token, String query) throws Exception {
        return sendOk("GET", chat(complaintId) + query, null, token);
    }

    private JsonNode read(String token, int upTo) throws Exception {
        return sendOk("POST", chat(complaintId) + "/read", Map.of("upTo", upTo), token);
    }

    private MvcResult upload(String token, Map<String, Object> data, MockMultipartFile... files) throws Exception {
        MockMultipartHttpServletRequestBuilder request = multipart(chat(complaintId))
                .file(new MockMultipartFile("data", "", "application/json", objectMapper.writeValueAsBytes(data)));
        for (MockMultipartFile file : files) {
            request.file(file);
        }
        return mvc.perform(request.header("Authorization", "Bearer " + token)).andReturn();
    }

    private static MockMultipartFile png(String name) {
        return new MockMultipartFile("files", name, "image/png", PNG);
    }

    private int unreadInList(String token) throws Exception {
        JsonNode list = sendOk("GET", "/api/v1/complaints", null, token);
        return StreamSupport.stream(list.get("content").spliterator(), false)
                .filter(c -> c.get("id").asString().equals(complaintId))
                .findFirst().orElseThrow().get("unreadMessages").asInt();
    }

    private List<JsonNode> notifications(String token) throws Exception {
        JsonNode page = sendOk("GET", "/api/v1/notifications?size=50", null, token);
        return StreamSupport.stream(page.get("content").spliterator(), false).toList();
    }

    private String staff(World world, String role, String name) throws Exception {
        String mobile = randomMobile();
        UUID userId = data.user(mobile, name, UserStatus.ACTIVE).getId();
        data.membership(userId, world.societyId(), role, SocietyMembership.Status.ACTIVE);
        return accessToken(mobile);
    }

    // ------------------------------------------------------------------ conversation

    @Test
    void theFlatAndTheOfficeTalkWithReadMarksAndUnreadCounts() throws Exception {
        JsonNode first = say(w.resident101Token(), "The plumber has not come yet.");
        assertThat(first.get("number").asInt()).isOne();
        assertThat(first.get("side").asString()).isEqualTo("RESIDENT");
        assertThat(first.get("mine").asBoolean()).isTrue();
        assertThat(first.get("author").get("name").asString()).isEqualTo("Aarav Mehta");
        assertThat(first.get("attachments")).isEmpty();

        JsonNode office = page(w.adminToken(), "");
        assertThat(office.get("side").asString()).isEqualTo("OFFICE");
        assertThat(office.get("canSend").asBoolean()).isTrue();
        assertThat(office.get("unread").asInt()).isOne();
        assertThat(office.get("messages")).hasSize(1);
        assertThat(office.get("messages").get(0).get("mine").asBoolean()).isFalse();
        assertThat(office.get("messages").get(0).get("clientId").isNull()).as("only the author sees it").isTrue();
        assertThat(unreadInList(w.adminToken())).isOne();
        assertThat(page(w.resident101Token(), "").get("read").get("office").asInt()).as("not seen yet").isZero();

        // The office reads it ("seen" for the resident) and answers.
        assertThat(read(w.adminToken(), 1).get("mine").asInt()).isOne();
        assertThat(page(w.resident101Token(), "").get("read").get("office").asInt()).isOne();
        JsonNode reply = say(w.adminToken(), "Our plumber will come at 4 PM.");
        assertThat(reply.get("number").asInt()).isEqualTo(2);
        assertThat(reply.get("side").asString()).isEqualTo("OFFICE");
        assertThat(unreadInList(w.adminToken())).as("one's own messages are never unread").isZero();

        // The resident's next poll brings the answer; the badge, the list and the complaint count it.
        JsonNode poll = page(w.resident101Token(), "?after=1");
        assertThat(poll.get("messages")).hasSize(1);
        assertThat(poll.get("messages").get(0).get("body").asString()).isEqualTo("Our plumber will come at 4 PM.");
        assertThat(poll.get("hasMore").asBoolean()).isFalse();
        assertThat(poll.get("lastNumber").asInt()).isEqualTo(2);
        assertThat(poll.get("unread").asInt()).isOne();
        JsonNode badge = sendOk("GET", "/api/v1/complaints/unread", null, w.resident101Token());
        assertThat(badge.get("messages").asLong()).isOne();
        assertThat(badge.get("complaints").asLong()).isOne();
        assertThat(unreadInList(w.resident101Token())).isOne();
        assertThat(sendOk("GET", "/api/v1/complaints/" + complaintId, null, w.resident101Token())
                .get("unreadMessages").asInt()).isOne();

        // Reading clears them, and the office sees that the resident has read its answer.
        assertThat(read(w.resident101Token(), 2).get("mine").asInt()).isEqualTo(2);
        badge = sendOk("GET", "/api/v1/complaints/unread", null, w.resident101Token());
        assertThat(badge.get("messages").asLong()).isZero();
        assertThat(badge.get("complaints").asLong()).isZero();
        assertThat(page(w.adminToken(), "").get("read").get("residents").asInt()).isEqualTo(2);
        // A read position never moves back, nor past the last message.
        assertThat(read(w.resident101Token(), 1).get("mine").asInt()).isEqualTo(2);
        assertThat(read(w.resident101Token(), 99).get("mine").asInt()).isEqualTo(2);
        send("POST", chat(complaintId) + "/read", Map.of("upTo", -1), w.resident101Token())
                .andExpect(status().isBadRequest());
        assertThat(page(w.resident101Token(), "?after=2").get("messages")).isEmpty();

        // The old comments endpoint (dashboard) writes into the same numbered conversation.
        JsonNode comment = sendOk("POST", "/api/v1/complaints/" + complaintId + "/comments",
                Map.of("body", "The plumber is at the gate."), w.adminToken());
        assertThat(comment.get("number").asInt()).isEqualTo(3);
        assertThat(comment.get("side").asString()).isEqualTo("OFFICE");
        JsonNode detail = sendOk("GET", "/api/v1/complaints/" + complaintId, null, w.resident101Token());
        assertThat(detail.get("comments").valueStream().map(c -> c.get("number").asInt()).toList())
                .containsExactly(1, 2, 3);
        assertThat(detail.get("unreadMessages").asInt()).isOne();
    }

    @Test
    void theConversationIsReadBackInPagesAndPolledForward() throws Exception {
        for (int i = 1; i <= 35; i++) {
            say(i % 2 == 0 ? w.adminToken() : w.resident101Token(), "Message " + i);
        }
        JsonNode newest = page(w.resident101Token(), "");
        assertThat(newest.get("messages")).hasSize(30);
        assertThat(newest.get("messages").get(0).get("number").asInt()).isEqualTo(6);
        assertThat(newest.get("messages").get(29).get("number").asInt()).isEqualTo(35);
        assertThat(newest.get("hasMore").asBoolean()).isTrue();
        JsonNode older = page(w.resident101Token(), "?before=6");
        assertThat(older.get("messages").valueStream().map(m -> m.get("number").asInt()).toList())
                .containsExactly(1, 2, 3, 4, 5);
        assertThat(older.get("hasMore").asBoolean()).isFalse();
        JsonNode forward = page(w.resident101Token(), "?after=30&size=3");
        assertThat(forward.get("messages").valueStream().map(m -> m.get("number").asInt()).toList())
                .containsExactly(31, 32, 33);
        assertThat(forward.get("hasMore").asBoolean()).isTrue();
        assertThat(page(w.resident101Token(), "?size=500").get("messages")).hasSize(35);

        send("GET", chat(complaintId) + "?before=10&after=2", null, w.resident101Token()).andExpect(status().isBadRequest());
        send("GET", chat(complaintId) + "?after=-1", null, w.resident101Token()).andExpect(status().isBadRequest());
        send("GET", chat(complaintId) + "?before=0", null, w.resident101Token()).andExpect(status().isBadRequest());
    }

    @Test
    void filesAreImagesOrPdfsUpToThreeAndOpenThroughSignedLinks() throws Exception {
        MvcResult sent = upload(w.resident101Token(), Map.of("body", ""), png("leak.png"),
                new MockMultipartFile("files", "bill.pdf", "application/pdf", PDF));
        assertThat(sent.getResponse().getStatus()).isEqualTo(201);
        JsonNode message = body(sent);
        assertThat(message.get("body").asString()).isEmpty();
        assertThat(message.get("attachments")).hasSize(2);
        JsonNode image = message.get("attachments").get(0);
        assertThat(image.get("contentType").asString()).isEqualTo("image/png");
        assertThat(image.get("name").asString()).isEqualTo("leak.png");
        assertThat(image.get("sizeBytes").asLong()).isEqualTo(PNG.length);

        // The office opens the PDF through its signed link, without logging in again.
        JsonNode pdf = page(w.adminToken(), "").get("messages").get(0).get("attachments").get(1);
        assertThat(pdf.get("contentType").asString()).isEqualTo("application/pdf");
        URI link = URI.create(pdf.get("url").asString());
        byte[] downloaded = mvc.perform(get(link.getRawPath() + "?" + link.getRawQuery()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        assertThat(downloaded).isEqualTo(PDF);

        // Text and a photo together; the office's notification says a file came when there is no text.
        assertThat(upload(w.resident101Token(), Map.of("body", "This is the leak."), png("tap.png"))
                .getResponse().getStatus()).isEqualTo(201);
        assertThat(notifications(w.adminToken()).stream().map(n -> n.get("body").asString()).toList())
                .contains("Aarav Mehta (A-101): Sent 2 files", "Aarav Mehta (A-101): This is the leak.");

        // Refused, and nothing stored: four files, a file that is not an image or PDF, nothing to send, too long.
        MvcResult four = upload(w.resident101Token(), Map.of("body", "Four photos"), png("1.png"), png("2.png"),
                png("3.png"), png("4.png"));
        assertThat(four.getResponse().getStatus()).isEqualTo(400);
        assertThat(body(four).get("code").asString()).isEqualTo("VALIDATION_FAILED");
        MvcResult text = upload(w.resident101Token(), Map.of("body", "My notes"),
                new MockMultipartFile("files", "notes.txt", "text/plain", "hello".getBytes(StandardCharsets.US_ASCII)));
        assertThat(text.getResponse().getStatus()).isEqualTo(415);
        send("POST", chat(complaintId), Map.of("body", "   "), w.resident101Token()).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        send("POST", chat(complaintId), Map.of("body", "x".repeat(1001)), w.resident101Token())
                .andExpect(status().isBadRequest());
        assertThat(page(w.resident101Token(), "").get("lastNumber").asInt()).isEqualTo(2);
    }

    @Test
    void aMessageSentAgainAfterALostAnswerIsStoredOnce() throws Exception {
        UUID clientId = UUID.randomUUID();
        JsonNode first = sendOk("POST", chat(complaintId), Map.of("body", "Hello?", "clientId", clientId),
                w.resident101Token());
        JsonNode again = sendOk("POST", chat(complaintId), Map.of("body", "Hello?", "clientId", clientId),
                w.resident101Token());
        assertThat(again.get("id").asString()).isEqualTo(first.get("id").asString());
        assertThat(again.get("clientId").asString()).isEqualTo(clientId.toString());
        assertThat(page(w.resident101Token(), "").get("messages")).hasSize(1);
        assertThat(notifications(w.adminToken()).stream().filter(n -> n.get("body").asString().endsWith("Hello?")))
                .hasSize(1);
        // The id belongs to its author: someone else's message with the same id is a new message.
        assertThat(sendOk("POST", chat(complaintId), Map.of("body", "Yes?", "clientId", clientId), w.adminToken())
                .get("number").asInt()).isEqualTo(2);
    }

    // ------------------------------------------------------------------ who sees what

    @Test
    void internalNotesStayWithTheOffice() throws Exception {
        JsonNode note = sendOk("POST", chat(complaintId), Map.of("body", "Vendor quote Rs 2,500", "internal", true),
                w.adminToken());
        assertThat(note.get("internal").asBoolean()).isTrue();
        assertThat(note.get("number").asInt()).isOne();
        say(w.adminToken(), "A plumber is on the way.");
        sendOk("POST", chat(complaintId), Map.of("body", "Paid the vendor", "internal", true), w.adminToken());

        JsonNode resident = page(w.resident101Token(), "");
        assertThat(resident.get("messages").valueStream().map(m -> m.get("number").asInt()).toList()).containsExactly(2);
        assertThat(resident.get("lastNumber").asInt()).isEqualTo(2);
        assertThat(resident.get("unread").asInt()).isOne();
        assertThat(resident.get("read").get("office").asInt()).as("not how far the office read its notes").isEqualTo(2);
        assertThat(page(w.resident101Token(), "?after=0").get("messages")).hasSize(1);
        assertThat(sendOk("GET", "/api/v1/complaints/unread", null, w.resident101Token()).get("messages").asLong()).isOne();
        assertThat(sendOk("GET", "/api/v1/complaints/" + complaintId, null, w.resident101Token()).get("comments"))
                .hasSize(1);
        assertThat(page(w.adminToken(), "").get("messages")).hasSize(3);

        send("POST", chat(complaintId), Map.of("body", "Secret", "internal", true), w.resident101Token())
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
        assertThat(notifications(w.resident101Token()).stream()
                .filter(n -> "COMPLAINT_CHAT".equals(n.get("referenceType").asString()))
                .map(n -> n.get("body").asString()).toList()).containsExactly("A plumber is on the way.");
    }

    @Test
    void onlyTheFlatAndTheOfficeTakePart() throws Exception {
        say(w.resident101Token(), "Hello");
        String read = chat(complaintId) + "/read";

        // Another flat's resident and the guard.
        for (String token : List.of(w.resident102Token(), w.guardToken())) {
            send("GET", chat(complaintId), null, token).andExpect(status().isForbidden());
            send("POST", chat(complaintId), Map.of("body", "Hi"), token).andExpect(status().isForbidden());
            send("POST", read, Map.of("upTo", 1), token).andExpect(status().isForbidden());
        }
        assertThat(sendOk("GET", "/api/v1/complaints/unread", null, w.resident102Token()).get("messages").asLong())
                .isZero();

        // Staff who only see complaints read along but cannot answer.
        String readOnly = staff(w, "READ_ONLY_ADMIN", "Rohit Readonly");
        JsonNode view = page(readOnly, "");
        assertThat(view.get("side").asString()).isEqualTo("OFFICE");
        assertThat(view.get("canSend").asBoolean()).isFalse();
        assertThat(view.get("messages")).hasSize(1);
        send("POST", chat(complaintId), Map.of("body", "Hi"), readOnly).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ACCESS_DENIED"));

        // Another society's office and residents: as if the complaint did not exist (guards never reach complaints).
        World other = worlds().build("Other Chat Society");
        for (String token : List.of(other.adminToken(), other.resident101Token())) {
            send("GET", chat(complaintId), null, token).andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value("COMPLAINT_NOT_FOUND"));
            send("POST", chat(complaintId), Map.of("body", "Hi"), token).andExpect(status().isNotFound());
            send("POST", read, Map.of("upTo", 1), token).andExpect(status().isNotFound());
        }
        send("GET", chat(complaintId), null, other.guardToken()).andExpect(status().isForbidden());
        String theirs = raise(other, other.resident101Token(), other.flat101());
        sendOk("POST", chat(theirs), Map.of("body", "Our lift is stuck"), other.resident101Token());
        send("GET", chat(theirs), null, w.adminToken()).andExpect(status().isNotFound());
        assertThat(unreadInList(w.adminToken())).isOne();
        assertThat(page(w.adminToken(), "").get("messages")).hasSize(1);
    }

    @Test
    void aResidentWhoAlsoHandlesComplaintsTalksForTheirFlat() throws Exception {
        sendOk("POST", "/api/v1/roles/HELPDESK_MANAGER/members", Map.of("userId", w.resident101UserId()), w.adminToken());
        String desk = accessToken(w.resident101Mobile());

        JsonNode own = sendOk("POST", chat(complaintId), Map.of("body", "Any news?"), desk);
        assertThat(own.get("side").asString()).isEqualTo("RESIDENT");
        send("POST", chat(complaintId), Map.of("body", "Note", "internal", true), desk).andExpect(status().isForbidden());

        // Another flat's complaint: they answer it for the office.
        complaintId = raise(w, w.resident102Token(), w.flat102());
        JsonNode answer = sendOk("POST", chat(complaintId), Map.of("body", "We are on it."), desk);
        assertThat(answer.get("side").asString()).isEqualTo("OFFICE");
        assertThat(sendOk("POST", chat(complaintId), Map.of("body", "Checked", "internal", true), desk)
                .get("internal").asBoolean()).isTrue();
    }

    @Test
    void aClosedComplaintTakesOnlyInternalNotes() throws Exception {
        say(w.resident101Token(), "Hello");
        for (String status : List.of("IN_PROGRESS", "RESOLVED")) {
            sendOk("PATCH", "/api/v1/complaints/" + complaintId + "/status", Map.of("status", status), w.adminToken());
        }
        assertThat(say(w.resident101Token(), "Still dripping a little").get("number").asInt())
                .as("a resolved complaint still takes messages").isEqualTo(2);
        sendOk("PATCH", "/api/v1/complaints/" + complaintId + "/status", Map.of("status", "CLOSED"), w.resident101Token());

        JsonNode closed = page(w.resident101Token(), "");
        assertThat(closed.get("canSend").asBoolean()).isFalse();
        assertThat(closed.get("status").asString()).isEqualTo("CLOSED");
        send("POST", chat(complaintId), Map.of("body", "Again"), w.resident101Token()).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("COMPLAINT_CLOSED"));
        send("POST", chat(complaintId), Map.of("body", "Again"), w.adminToken()).andExpect(status().isConflict());
        assertThat(sendOk("POST", chat(complaintId), Map.of("body", "Closed after the visit", "internal", true),
                w.adminToken()).get("number").asInt()).isEqualTo(3);
        assertThat(page(w.adminToken(), "").get("canSend").asBoolean()).isFalse();
        // Reading stays possible.
        assertThat(read(w.resident101Token(), 2).get("mine").asInt()).isEqualTo(2);
    }

    // ------------------------------------------------------------------ notifications

    @Test
    void eachSideIsToldOfTheOthersMessages() throws Exception {
        String helpdesk = staff(w, "HELPDESK_MANAGER", "Hema Helpdesk");
        UUID helpdeskId = UUID.fromString(sendOk("GET", "/api/v1/complaints/assignees", null, w.adminToken())
                .valueStream().filter(u -> u.get("name").asString().equals("Hema Helpdesk")).findFirst().orElseThrow()
                .get("id").asString());

        // Nobody assigned yet: everyone who handles complaints hears of a resident's message.
        say(w.resident101Token(), "First message");
        assertThat(notifications(helpdesk).stream().map(n -> n.get("body").asString()).toList())
                .contains("Aarav Mehta (A-101): First message");
        JsonNode toOffice = notifications(w.adminToken()).stream()
                .filter(n -> n.get("body").asString().endsWith("First message")).findFirst().orElseThrow();
        assertThat(toOffice.get("title").asString()).startsWith("New message on CMP-");
        assertThat(toOffice.get("referenceType").asString()).isEqualTo("COMPLAINT");
        assertThat(toOffice.get("referenceId").asString()).isEqualTo(complaintId);

        // Assigned: only the assignee.
        sendOk("PUT", "/api/v1/complaints/" + complaintId, Map.of("assignedToUserId", helpdeskId), w.adminToken());
        say(w.resident101Token(), "Second message");
        assertThat(notifications(helpdesk).stream().map(n -> n.get("body").asString()).toList())
                .contains("Aarav Mehta (A-101): Second message");
        assertThat(notifications(w.adminToken()).stream().map(n -> n.get("body").asString()).toList())
                .doesNotContain("Aarav Mehta (A-101): Second message");

        // The office's answer goes to the flat and opens the chat in the app.
        say(helpdesk, "Coming today.");
        JsonNode toFlat = notifications(w.resident101Token()).stream()
                .filter(n -> n.get("body").asString().equals("Coming today.")).findFirst().orElseThrow();
        assertThat(toFlat.get("type").asString()).isEqualTo("COMPLAINT_UPDATE");
        assertThat(toFlat.get("referenceType").asString()).isEqualTo("COMPLAINT_CHAT");
        assertThat(toFlat.get("referenceId").asString()).isEqualTo(complaintId);
        assertThat(toFlat.get("title").asString()).endsWith("from the society office");
        // An office reply through the old comments endpoint also opens the chat.
        sendOk("POST", "/api/v1/complaints/" + complaintId + "/comments", Map.of("body", "Plumber at the gate."),
                w.adminToken());
        assertThat(notifications(w.resident101Token()).stream()
                .filter(n -> n.get("body").asString().equals("Plumber at the gate.")).findFirst().orElseThrow()
                .get("referenceType").asString()).isEqualTo("COMPLAINT_CHAT");
        // Nobody is told of their own message.
        assertThat(notifications(helpdesk).stream().map(n -> n.get("body").asString()).toList())
                .doesNotContain("Coming today.");
    }
}
