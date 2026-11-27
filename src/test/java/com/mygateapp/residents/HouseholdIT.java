package com.mygateapp.residents;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.mygateapp.support.IntegrationTest;
import com.mygateapp.support.World;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * Family members and pets of a flat ({@code /flats/{flatId}/...}) as the Flutter app calls them, plus the two small
 * contract fixes: the visitor {@code type} filter and tolerant notification preferences.
 */
class HouseholdIT extends IntegrationTest {

    World world;
    String familyUrl;
    String petsUrl;

    @BeforeEach
    void setUp() throws Exception {
        world = worlds().build("Household Society");
        familyUrl = "/api/v1/flats/" + world.flat101() + "/family-members";
        petsUrl = "/api/v1/flats/" + world.flat101() + "/pets";
    }

    private static Map<String, Object> member(String name, String relation, String mobile, boolean minor, boolean appAccess) {
        Map<String, Object> body = new HashMap<>();
        body.put("name", name);
        body.put("relation", relation);
        body.put("mobile", mobile);
        body.put("minor", minor);
        body.put("appAccess", appAccess);
        return body;
    }

    @Test
    void registeredResidentsComeFirstAndAreReadOnly() throws Exception {
        JsonNode list = sendOk("GET", familyUrl, null, world.resident101Token());
        assertThat(list).hasSize(1);
        JsonNode owner = list.get(0);
        assertThat(owner.get("registeredResident").asBoolean()).isTrue();
        assertThat(owner.get("relation").isNull()).isTrue();
        assertThat(owner.get("userId").asString()).isEqualTo(world.resident101UserId().toString());

        send("PUT", familyUrl + "/" + owner.get("id").asString(), member("Aarav M", "OTHER", null, false, false),
                world.resident101Token())
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("REGISTERED_RESIDENT_READ_ONLY"));
        // Another flat's resident, and guards, cannot see the list.
        send("GET", familyUrl, null, world.resident102Token()).andExpect(status().isForbidden());
        send("GET", familyUrl, null, world.guardToken()).andExpect(status().isForbidden());
    }

    @Test
    void familyMemberCrudWithFlutterShapes() throws Exception {
        JsonNode child = sendOk("POST", familyUrl, member("Kabir Mehta", "SON", null, true, false), world.resident101Token());
        assertThat(child.get("relation").asString()).isEqualTo("SON");
        assertThat(child.get("minor").asBoolean()).isTrue();
        assertThat(child.get("appAccess").asBoolean()).isFalse();
        assertThat(child.get("registeredResident").asBoolean()).isFalse();

        JsonNode updated = sendOk("PUT", familyUrl + "/" + child.get("id").asString(),
                member("Kabir A Mehta", "SON", "9822000111", true, false), world.resident101Token());
        assertThat(updated.get("name").asString()).isEqualTo("Kabir A Mehta");
        assertThat(updated.get("mobile").asString()).isEqualTo("9822000111");

        // Children cannot get app access; app access needs a number.
        send("PUT", familyUrl + "/" + child.get("id").asString(), member("Kabir Mehta", "SON", "9822000111", true, true),
                world.resident101Token())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("appAccess"));
        send("POST", familyUrl, member("Lata Mehta", "MOTHER", null, false, true), world.resident101Token())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("mobile"));
        // A number already in the flat is rejected.
        send("POST", familyUrl, member("Lata Mehta", "MOTHER", world.resident101Mobile(), false, false), world.resident101Token())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("mobile"));

        send("DELETE", familyUrl + "/" + child.get("id").asString(), null, world.resident101Token())
                .andExpect(status().isNoContent());
        assertThat(sendOk("GET", familyUrl, null, world.resident101Token())).hasSize(1);
    }

    @Test
    void appAccessGivesASignInThatIsRemovedWithTheMember() throws Exception {
        String spouseMobile = randomMobile();
        JsonNode spouse = sendOk("POST", familyUrl, member("Priya Mehta", "SPOUSE", spouseMobile, false, true),
                world.resident101Token());
        assertThat(spouse.get("appAccess").asBoolean()).isTrue();
        assertThat(spouse.get("userId").isNull()).isFalse();

        // The spouse signs in as a resident of the flat and sees the same list, with their own record.
        String spouseToken = accessToken(spouseMobile);
        JsonNode seen = sendOk("GET", familyUrl, null, spouseToken);
        assertThat(seen).hasSize(2);
        assertThat(seen.get(1).get("userId").asString()).isEqualTo(spouse.get("userId").asString());
        sendOk("GET", "/api/v1/flats/" + world.flat101(), null, spouseToken);
        // ...but cannot change or remove their own record.
        send("DELETE", familyUrl + "/" + spouse.get("id").asString(), null, spouseToken)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("OWN_FAMILY_RECORD"));

        // Turning access off ends the membership and the sessions: the spouse is signed out at once.
        JsonNode off = sendOk("PUT", familyUrl + "/" + spouse.get("id").asString(),
                member("Priya Mehta", "SPOUSE", spouseMobile, false, false), world.resident101Token());
        assertThat(off.get("appAccess").asBoolean()).isFalse();
        assertThat(off.get("userId").isNull()).isTrue();
        send("GET", familyUrl, null, spouseToken).andExpect(status().isUnauthorized());

        // On again, then deleting the member removes the access too.
        sendOk("PUT", familyUrl + "/" + spouse.get("id").asString(),
                member("Priya Mehta", "SPOUSE", spouseMobile, false, true), world.resident101Token());
        String again = accessToken(spouseMobile);
        sendOk("GET", familyUrl, null, again);
        send("DELETE", familyUrl + "/" + spouse.get("id").asString(), null, world.resident101Token())
                .andExpect(status().isNoContent());
        send("GET", familyUrl, null, again).andExpect(status().isUnauthorized());
    }

    @Test
    void appAccessRejectsANumberThatBelongsToAnotherAccount() throws Exception {
        send("POST", familyUrl, member("Neha Sharma", "SISTER", world.resident102Mobile(), false, true), world.resident101Token())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("mobile"));
    }

    @Test
    void atMostTenFamilyMembers() throws Exception {
        for (int i = 0; i < 10; i++) {
            sendOk("POST", familyUrl, member("Member " + (char) ('A' + i), "RELATIVE", null, false, false), world.resident101Token());
        }
        send("POST", familyUrl, member("Member K", "RELATIVE", null, false, false), world.resident101Token())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("FAMILY_LIMIT_REACHED"));
    }

    @Test
    void petsCrud() throws Exception {
        String until = LocalDate.now().plusMonths(6).toString();
        Map<String, Object> bruno = new HashMap<>(Map.of("name", "Bruno", "species", "DOG", "breed", "Labrador",
                "vaccinatedUntil", until, "notes", "Friendly, red collar"));
        JsonNode pet = sendOk("POST", petsUrl, bruno, world.resident101Token());
        assertThat(pet.get("species").asString()).isEqualTo("DOG");
        assertThat(pet.get("vaccinatedUntil").asString()).isEqualTo(until);

        bruno.put("breed", null);
        JsonNode updated = sendOk("PUT", petsUrl + "/" + pet.get("id").asString(), bruno, world.resident101Token());
        assertThat(updated.get("breed").isNull()).isTrue();
        assertThat(sendOk("GET", petsUrl, null, world.resident101Token())).hasSize(1);

        bruno.put("vaccinatedUntil", LocalDate.now().plusYears(4).toString());
        send("POST", petsUrl, bruno, world.resident101Token())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("vaccinatedUntil"));
        // Another flat's pet id is not found here.
        send("DELETE", "/api/v1/flats/" + world.flat102() + "/pets/" + pet.get("id").asString(), null, world.resident102Token())
                .andExpect(status().isNotFound());
        send("DELETE", petsUrl + "/" + pet.get("id").asString(), null, world.resident101Token())
                .andExpect(status().isNoContent());

        bruno.put("vaccinatedUntil", until);
        for (int i = 0; i < 6; i++) {
            sendOk("POST", petsUrl, bruno, world.resident101Token());
        }
        send("POST", petsUrl, bruno, world.resident101Token())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PET_LIMIT_REACHED"));
    }

    @Test
    void visitorListFiltersByType() throws Exception {
        String from = java.time.Instant.now().plusSeconds(600).toString();
        String until = java.time.Instant.now().plusSeconds(7200).toString();
        sendOk("POST", "/api/v1/visitors/invites", Map.of("name", "Ravi Plumber", "mobile", "9822011122", "type", "SERVICE",
                "purpose", "Plumber · UrbanFix", "flatId", world.flat101(), "validFrom", from, "validUntil", until),
                world.resident101Token());
        sendOk("POST", "/api/v1/visitors/invites", Map.of("name", "Vikram Iyer", "mobile", "9822011133", "type", "GUEST",
                "purpose", "Family visit", "flatId", world.flat101(), "validFrom", from, "validUntil", until),
                world.resident101Token());

        JsonNode services = sendOk("GET", "/api/v1/visitors?scope=HISTORY&type=SERVICE", null, world.resident101Token());
        assertThat(services.get("content")).hasSize(1);
        assertThat(services.get("content").get(0).get("type").asString()).isEqualTo("SERVICE");
        assertThat(sendOk("GET", "/api/v1/visitors?scope=HISTORY", null, world.resident101Token()).get("content")).hasSize(2);
    }

    @Test
    void notificationPreferencesIgnoreUnknownTypes() throws Exception {
        JsonNode prefs = sendOk("PUT", "/api/v1/users/me/notification-preferences",
                Map.of("POLL", false, "EMERGENCY_ALERT", false, "SOMETHING_NEW", false), world.resident101Token());
        assertThat(prefs.get("POLL").asBoolean()).isFalse();
        // Safety alerts are mandatory and stay on.
        assertThat(prefs.get("EMERGENCY_ALERT").asBoolean()).isTrue();
        assertThat(prefs.has("SOMETHING_NEW")).isFalse();
    }
}
