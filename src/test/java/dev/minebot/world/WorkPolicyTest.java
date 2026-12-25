package dev.minebot.world;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class WorkPolicyTest {
    private static final String VALID = """
            {"allowedWorlds":["fixture"],"allowedRegions":[
             {"world":"fixture","dimension":"minecraft:overworld","min":[-5,0,-2],"max":[2,100,9]}],
             "deniedRegions":[
             {"world":"fixture","dimension":"minecraft:overworld","min":[0,0,0],"max":[1,20,1]}],
             "enableAI":false}
            """;

    @Test void badDenyCannotGrantWork(@TempDir Path dir) throws IOException {
        var file = dir.resolve("policy.json");
        assertFalse(WorkPolicy.load(file, "fixture").contains("minecraft:overworld", 2, 100, 9));
        Files.writeString(file, VALID);
        var policy = WorkPolicy.load(file, "fixture");
        assertTrue(policy.contains("minecraft:overworld", 2, 100, 9));
        assertFalse(policy.contains("minecraft:overworld", 1, 20, 1));
        assertFalse(policy.contains("minecraft:the_nether", 2, 100, 9));
        assertFalse(WorkPolicy.load(file, "other").contains("minecraft:overworld", 2, 100, 9));
        for (var broken : new String[] {
                VALID.replace("[1,20,1]", "[1,20]"),
                VALID.replace("[1,20,1]", "[1.1,20,1]"),
                VALID.replace("[1,20,1]", "[-1,20,1]"),
                VALID.replace("[1,20,1]", "[\"1\",20,1]"),
                VALID.replace("[1,20,1]", "[4294967296,20,1]"),
                VALID.replace("deniedRegions", "denied"),
                VALID.replace("\"deniedRegions\":", "\"deniedRegions\":[],\"deniedRegions\":"),
                VALID.replace("\"enableAI\"", "\"deniedRegions\":[],\"enableAI\""),
                VALID.replace("[\"fixture\"]", "[]"), VALID + "{}"
        }) {
            Files.writeString(file, broken);
            assertFalse(WorkPolicy.load(file, "fixture").contains("minecraft:overworld", 2, 100, 9), broken);
        }
    }
}
