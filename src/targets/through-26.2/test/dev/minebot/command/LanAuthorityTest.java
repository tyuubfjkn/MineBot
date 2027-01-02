package dev.minebot.command;

import com.mojang.brigadier.StringReader;
import java.util.UUID;
import net.minecraft.server.players.NameAndId;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LanAuthorityTest {
    private static final UUID BODY = UUID.fromString("00000000-0000-8000-8000-000000000123");

    @Test void onlyIntegratedCompanionIdentitiesLoseLanPrivileges() {
        var companion = new NameAndId(BODY, "mB-Partner");
        assertTrue(CompanionPermissions.restricted(true, companion));
        assertFalse(CompanionPermissions.restricted(false, companion));
        assertFalse(CompanionPermissions.restricted(true, new NameAndId(BODY, "OtherSynthetic")));
        assertFalse(CompanionPermissions.restricted(true, new NameAndId(UUID.randomUUID(), "MB-Other")));
    }

    @Test void greedyTailPreservesTheExactPacketForOneUse() throws Exception {
        var owner = UUID.randomUUID();
        for (String root : new String[]{"ai ", "minebot "}) {
            String tail = root.equals("ai ") ? "MineBot {请跟我走  \"now\"}  " : "talk MineBot 请跟我走  \"now\"  ";
            var parsed = CommandArguments.tail().parse(new StringReader(tail));
            assertEquals(tail, parsed);
            LocalOrder.fromPacket(owner, root + tail, () -> {
                assertFalse(LocalOrder.consume(owner, parsed));
                assertFalse(LocalOrder.consume(owner, root + parsed.stripTrailing()));
                assertTrue(LocalOrder.consume(owner, root + parsed));
                assertFalse(LocalOrder.consume(owner, root + parsed));
            });
        }
    }
}
