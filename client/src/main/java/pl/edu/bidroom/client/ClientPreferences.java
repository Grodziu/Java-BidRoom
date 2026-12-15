package pl.edu.bidroom.client;

import pl.edu.bidroom.common.Json;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Set;
import java.util.UUID;

/** Local UI preferences persisted alongside client state without credentials or tokens. */
public record ClientPreferences(boolean lightTheme, boolean soundEnabled, String catalogSort) {
    private static final String FILE_NAME = "preferences.json";
    private static final Set<String> VALID_SORTS = Set.of("ENDING_SOON", "MOST_BIDS", "HIGHEST_PRICE", "NEWEST");

    public ClientPreferences {
        if (catalogSort == null || !VALID_SORTS.contains(catalogSort)) {
            catalogSort = "ENDING_SOON";
        }
    }

    public static ClientPreferences defaults() {
        return new ClientPreferences(false, false, "ENDING_SOON");
    }

    public static ClientPreferences load(Path dataDir) {
        if (dataDir == null) return defaults();
        Path file = dataDir.resolve(FILE_NAME);
        if (!Files.isRegularFile(file)) return defaults();
        try {
            ClientPreferences loaded = Json.MAPPER.readValue(Files.readAllBytes(file), ClientPreferences.class);
            return loaded == null ? defaults() : loaded;
        } catch (Exception ignored) {
            return defaults();
        }
    }

    public void save(Path dataDir) throws IOException {
        if (dataDir == null) return;
        Files.createDirectories(dataDir);
        Path target = dataDir.resolve(FILE_NAME);
        Path temp = dataDir.resolve(FILE_NAME + "." + UUID.randomUUID() + ".tmp");
        try {
            Files.write(temp, Json.bytes(this));
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
    }
}
