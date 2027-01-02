package dev.minebot.release;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipFile;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

/** Mutate individual selectors in real, already-remapped classes, independently of the archive digest. */
class RemappedDistributionTest {
    @TestFactory List<DynamicTest> rejectsBrokenBindings() throws IOException {
        var target = ReleaseTarget.current();
        if (target.remap() == null) return List.of();
        Path jar = target.remap().reference();
        return List.of(
                edit(jar, "CommandSpacing", "CommandDispatcher;", "CommandDispatchex;"),
                edit(jar, "CommandSpacing", "remap", "remax"),
                edit(jar, "CommandSpacing", "parseNodes", "parseNodex"),
                edit(jar, "CommandSpacing", "getCompletionSuggestions(", "getCompletionSuggestionx("),
                edit(jar, "CommandSpacing", "StringReader;skip()V", "StringReader;step()V"),
                edit(jar, "CommandSpacing", "CommandNode;listSuggestions(", "CommandNode;lostSuggestions("),
                edit(jar, "HostPacketHook", "class_3244", "class_3245"),
                edit(jar, "HostPacketHook", "method_58590", "method_58591"),
                edit(jar, "HostPacketHook", "method_45010", "method_45011"),
                edit(jar, "HostPacketHook", "method_9249", "method_9248"),
                edit(jar, "HostPacketHook", "require", "requirx"),
                edit(jar, "PlacementHook", "method_7708", "field_00001"),
                edit(jar, "PlacementHook", "method_7708", "method_001("),
                edit(jar, "PlacementHook", "method_7708", "method_1(I)"),
                edit(jar, "PlacementHook", "method_7708", "method_1()X"),
                edit(jar, "BlockWriteHook", "method_16675(III", "method_16675(IIX"),
                edit(jar, "ListenerConnection", "field_45013", "method_4501"),
                edit(jar, "DisplayText", "method_48911", "field_000001"),
                edit(jar, "IntegratedPermissionsHook", "method_3835", "method_3836"),
                edit(jar, "IntegratedPermissionsHook", "class_12086", "class_12087"),
                edit(jar, "IntegratedPermissionsHook", "HEAD", "TAIL"),
                edit(jar, "IntegratedPermissionsHook", "cancellable", "cancellablx"),
                edit(jar, "LanCommandGrantHook", "method_14569", "method_14568"),
                edit(jar, "LanCommandGrantHook", "class_3324", "class_3325"),
                edit(jar, "LanCommandGrantHook", "field_14350", "field_14353"),
                edit(jar, "LanCommandGrantHook", "field_14350:Z", "field_14350:V"),
                edit(jar, "LanCommandGrantHook", "(ZLnet/minecraft/class_11560;)Z", "(ZLnet/minecraft/class_11560;)I"),
                edit(jar, "LanCommandGrantHook", "FIELD", "WRONG"),
                edit(jar, "LanCommandGrantHook", "opcode", "opcodx"));
    }

    private static DynamicTest edit(Path jar, String hook, String from, String to) {
        return dynamicTest(hook + " rejects " + to, () -> {
            String name = "dev/minebot/mixin/" + hook + ".class";
            byte[] original;
            try (var zip = new ZipFile(jar.toFile())) {
                original = zip.getInputStream(zip.getEntry(name)).readAllBytes();
            }
            RemappedClasses.check(name, original, 21);
            // An equal-length ASCII substitution preserves the constant pool layout.
            String text = new String(original, ISO_8859_1);
            assertTrue(text.contains(from), from);
            assertEquals(from.length(), to.length());
            byte[] changed = text.replace(from, to).getBytes(ISO_8859_1);
            var failure = assertThrows(IllegalStateException.class, () -> RemappedClasses.check(name, changed, 21));
            // The grant hook also checks the exact field. Require the earlier descriptor guard
            // itself to reject void, so the hook-specific check cannot conceal its removal.
            if (to.endsWith(":V")) assertEquals("Void field in " + name, failure.getMessage());
        });
    }
}
