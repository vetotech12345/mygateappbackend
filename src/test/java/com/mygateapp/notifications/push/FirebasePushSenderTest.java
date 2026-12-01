package com.mygateapp.notifications.push;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.google.api.client.json.gson.GsonFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.util.Base64;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Verifies that the Firebase Admin SDK initialises from a service-account file with this project's dependency set
 * (Firestore / Cloud Storage excluded). Uses a freshly generated, throw-away key: no network call is made and no
 * real Firebase project is involved, so actual delivery is NOT tested here.
 */
class FirebasePushSenderTest {

    @TempDir
    Path dir;

    @Test
    void initialisesFromAServiceAccountFile() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        String pem = "-----BEGIN PRIVATE KEY-----\\n"
                + Base64.getEncoder().encodeToString(generator.generateKeyPair().getPrivate().getEncoded())
                + "\\n-----END PRIVATE KEY-----\\n";
        Path credentials = dir.resolve("service-account.json");
        Files.writeString(credentials, """
                {
                  "type": "service_account",
                  "project_id": "mygateapp-test",
                  "private_key_id": "test-key-id",
                  "private_key": "%s",
                  "client_email": "push@mygateapp-test.iam.gserviceaccount.com",
                  "client_id": "1234567890",
                  "token_uri": "https://oauth2.googleapis.com/token"
                }
                """.formatted(pem));
        FirebasePushSender sender = new FirebasePushSender(credentials.toString());
        assertThat(sender.name()).isEqualTo("firebase");
        // A second instance reuses the already initialised Firebase app.
        assertThat(new FirebasePushSender(credentials.toString()).name()).isEqualTo("firebase");
    }

    @Test
    void sosPushNamesTheAndroidChannelOnTheWire() throws Exception {
        PushSender.PushMessage sos = new PushSender.PushMessage("SOS: Medical", "A-1204", Map.of("type", "EMERGENCY_ALERT"),
                true, "emergency_alerts");
        String json = GsonFactory.getDefaultInstance().toString(FirebasePushSender.toFcmMessage("token", sos));
        assertThat(json).contains("\"channel_id\":\"emergency_alerts\"").contains("\"priority\":\"high\"");

        PushSender.PushMessage visitor = new PushSender.PushMessage("Guest at the gate", "Main Gate",
                Map.of("type", "VISITOR_APPROVAL_REQUEST"), true, null);
        assertThat(GsonFactory.getDefaultInstance().toString(FirebasePushSender.toFcmMessage("token", visitor)))
                .doesNotContain("channel_id");
    }

    @Test
    void missingCredentialsFileFailsFast() {
        assertThatThrownBy(() -> new FirebasePushSender(dir.resolve("absent.json").toString()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("FIREBASE_CREDENTIALS_PATH");
    }
}
