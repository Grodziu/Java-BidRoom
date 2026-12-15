package pl.edu.bidroom.client;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

final class ClientPreferencesTest {
    @Test void savesAndLoadsPreferencesSafely(@TempDir Path dir) throws Exception {
        assertEquals(ClientPreferences.defaults(), ClientPreferences.load(dir));
        ClientPreferences custom = new ClientPreferences(true, true, "HIGHEST_PRICE");
        custom.save(dir);
        assertEquals(custom, ClientPreferences.load(dir));

        Files.writeString(dir.resolve("preferences.json"), "{broken json");
        assertEquals(ClientPreferences.defaults(), ClientPreferences.load(dir));
    }

    @Test void invalidSortFallsBackToEndingSoon() {
        ClientPreferences sanitized = new ClientPreferences(false, true, "INVALID_SORT");
        assertEquals("ENDING_SOON", sanitized.catalogSort());
    }
}
