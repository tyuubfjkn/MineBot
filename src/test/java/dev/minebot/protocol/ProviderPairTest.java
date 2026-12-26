package dev.minebot.protocol;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.GroupPrincipal;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ProviderPairTest {
    private static Map<String, Object> attributes(int uid, String group, int mode, int links) {
        return Map.of("uid", uid, "group", (GroupPrincipal) () -> group, "mode", mode, "nlink", links);
    }

    @Test void rejectLaxRestoresOfTheWizardSystemPair() throws IOException {
        ProviderPair.requireSystemMetadata(attributes(0, "minebot", 040750, 2), true);
        ProviderPair.requireSystemMetadata(attributes(0, "minebot", 0100640, 1), false);
        for (boolean directory : new boolean[]{true, false}) {
            int mode = directory ? 0750 : 0640;
            for (var invalid : java.util.List.of(attributes(1, "minebot", mode, 1),
                    attributes(0, "users", mode, 1), attributes(0, "minebot", mode | 0004, 1),
                    attributes(0, "minebot", mode | 0020, 1), attributes(0, "minebot", mode | 02000, 1)))
                assertThrows(IOException.class, () -> ProviderPair.requireSystemMetadata(invalid, directory));
        }
        assertThrows(IOException.class, () ->
                ProviderPair.requireSystemMetadata(attributes(0, "minebot", 0640, 2), false));
    }

    @Test void systemPairMustHaveVerifiableOwnershipAndModes(@TempDir Path temp) throws Exception {
        // ZIP paths are isolated from the host, have no Unix ownership and contain only synthetic data.
        try (var zip = FileSystems.newFileSystem(temp.resolve("restore.zip"), Map.of("create", "true"))) {
            var id = UUID.randomUUID();
            for (var name : new String[]{"/rehearsal", "/etc/minebot"}) {
                var dir = Files.createDirectories(zip.getPath(name));
                Files.writeString(dir.resolve("provider.json"), """
                        {"id":"%s","endpoint":"https://example.invalid","model":"test","verified":false}
                        """.formatted(id));
                Files.writeString(dir.resolve("api-key"), id + "\n" + UUID.randomUUID() + "\n");
                if (name.equals("/rehearsal")) assertEquals("test", ProviderPair.load(dir).model);
                else assertThrows(IOException.class, () -> ProviderPair.load(dir));
            }
        }
    }
}
