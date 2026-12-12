package com.mygateapp.complaints.service;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** What a chat notification says about a message: its text, cut for a phone's notification, or its files. */
class ComplaintChatPreviewTest {

    @Test
    void shortTextIsShownAsItIs() {
        assertThat(ComplaintChatService.preview("The plumber is here.", 0)).isEqualTo("The plumber is here.");
        assertThat(ComplaintChatService.preview("See the photo", 1)).isEqualTo("See the photo");
    }

    @Test
    void longTextIsCutTo200Characters() {
        assertThat(ComplaintChatService.preview("a".repeat(1000), 0)).hasSize(200).endsWith("…");
        assertThat(ComplaintChatService.preview("b".repeat(200), 0)).isEqualTo("b".repeat(200));
    }

    @Test
    void aMessageWithOnlyFilesSaysHowMany() {
        assertThat(ComplaintChatService.preview("", 1)).isEqualTo("Sent a file");
        assertThat(ComplaintChatService.preview("", 3)).isEqualTo("Sent 3 files");
    }
}
