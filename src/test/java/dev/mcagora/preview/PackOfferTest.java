package dev.mcagora.preview;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class PackOfferTest {
    private static final String URL = "https://assets.example.org/mcagora-26.1.2.zip";
    private static final String HASH = "A3".repeat(20);

    @Test void optionalIsOffWithoutACompleteOfferAndRequiredNeverSilentlyDowngrades() {
        assertNull(PackOffer.parse("recommended", "", ""));
        assertNull(PackOffer.parse("off", URL, HASH));
        assertThrows(IllegalArgumentException.class, () -> PackOffer.parse("required", "", ""));
        assertThrows(IllegalArgumentException.class, () -> PackOffer.parse("require", URL, HASH));
        assertThrows(IllegalArgumentException.class, () -> PackOffer.parse("recommended", URL, ""));
        assertThrows(IllegalArgumentException.class, () -> PackOffer.parse("recommended", URL, "x".repeat(40)));
        var recommended = PackOffer.parse("recommended", URL, HASH);
        var required = PackOffer.parse("required", URL, HASH.toLowerCase());
        assertTrue(required.required());
        assertFalse(recommended.required());
        assertEquals(20, recommended.hash().length);
        assertEquals(recommended.id(), required.id());
        assertNotEquals(required.id(), PackOffer.parse("required", URL, "a".repeat(40)).id());
    }

    @Test void rejectsLocalhostCredentialsAndHomepageWithoutEchoingTheUrl() {
        for (String bad : List.of("https://localhost/a.zip", "https://localhost./a.zip", "https://a.localhost/a.zip",
                "https://127.0.0.1/a.zip", "https://[::1]/a.zip", "https://192.168.0.1/a.zip", "file:///a.zip",
                "https://example.org/", "http://example.org/a.zip", "https://name:password@example.org/a.zip",
                "https://bad name.org/a.zip", "https://example.org:65536/a.zip", URL + "#fragment", URL + "?token=x")) {
            var failure = assertThrows(IllegalArgumentException.class, () -> PackOffer.parse("recommended", bad, HASH));
            assertFalse(failure.getMessage().contains(bad));
        }
    }
}
