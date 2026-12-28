package dev.minebot.panel;

import io.netty.buffer.Unpooled;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.Identifier;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PanelProtocolTest {
    private static final PanelState.Entry ONE = new PanelState.Entry("小星_1", "Following · 2/6", true, true);

    @Test void all255EntriesSurviveRoundTripWithoutClearingThePanel() {
        var roster = java.util.stream.IntStream.rangeClosed(1, 255)
                .mapToObj(i -> new PanelState.Entry("Bot" + i, "Offline", false, i > 253)).toList();
        var buffer = buffer();
        PanelProtocol.Update.CODEC.encode(buffer, new PanelProtocol.Update(roster));
        var state = decode(buffer);
        assertEquals(roster, state.entries());
        assertEquals(2, state.alerts());
        assertEquals(0, state.online());
    }

    @Test
    void publishedSnapshotDoesNotTrackLaterMutations() {
        var entries = new ArrayList<PanelState.Entry>();
        var state = new PanelState(true, false, entries, false, "Off", 10);
        entries.add(new PanelState.Entry("Two", "idle", true));
        assertTrue(state.entries().isEmpty());
        assertThrows(UnsupportedOperationException.class, () -> state.entries().add(ONE));
    }

    @Test
    void onlyMatchingServerDeclarationCanTriggerSubscription() {
        var requests = new AtomicInteger();
        PanelProtocol.subscribe(Set.of(), requests::incrementAndGet);
        PanelProtocol.subscribe(Set.of(Identifier.parse("minebot:panel_subscribe_v1")), requests::incrementAndGet);
        assertEquals(0, requests.get());
        PanelProtocol.subscribe(Set.of(Identifier.parse("minebot:panel_subscribe_v2")), requests::incrementAndGet);
        assertEquals(1, requests.get());
    }

    @Test
    void remoteWireCarriesOnlyDisplayEntriesAndCannotGrantHostPrivileges() {
        var other = new PanelState.Entry("Nova", "Offline", false);
        var entries = List.of(ONE, other);
        var source = new PanelState(false, true, entries, true, "private model", 23);
        var buf = buffer();
        PanelProtocol.Update.CODEC.encode(buf, PanelProtocol.Update.from(source));
        var expected = buffer().writeByte(2).writeByte(2);
        for (var e : entries) {
            expected.writeUtf(e.name());
            expected.writeUtf(e.status());
            expected.writeBoolean(e.online());
            expected.writeBoolean(e.alert());
        }
        assertEquals(expected, buf);
        assertEquals(PanelState.remote(entries), decode(buf));
        assertNull(PanelProtocol.Update.from(new PanelState(true, false, entries, false, "Off", 10)).state());
    }

    @Test
    void outboundRedactionKeepsTeamCountsButMixedIncomingPayloadsAreRejected() {
        var nova = new PanelState.Entry("Nova", "Offline", false);
        var atlas = new PanelState.Entry("Atlas!", "Idle", true);
        var entries = List.of(atlas, nova, new PanelState.Entry("a".repeat(65), "Idle", false));
        var state = PanelState.remote(entries);
        var buf = buffer();
        PanelProtocol.Update.CODEC.encode(buf, PanelProtocol.Update.from(state));
        var received = decode(buf);
        assertNotNull(received);
        assertEquals(3, received.entries().size());
        assertEquals(1, received.online());
        assertEquals(nova, received.entries().get(1));
        assertEquals("-", received.entries().getFirst().name());
        var forged = entry("Nova", "Offline").setByte(1, 2);
        forged.writeUtf("Atlas!").writeUtf("Idle").writeBoolean(true).writeBoolean(false);
        assertNull(decode(forged));
        var changes = new PanelServer.Subscription();
        assertNotNull(changes.change(state));
        var redacted = PanelState.remote(List.of(atlas));
        assertEquals(1, changes.change(redacted).state().online());
        assertNull(changes.change(redacted));
    }

    @Test
    void losingPermissionOrAllBindingsClearsPreviousDisplay() {
        var buf = buffer();
        PanelProtocol.Update.CODEC.encode(buf, PanelProtocol.Update.from(null));
        assertNull(decode(buf));
        assertNull(PanelProtocol.Update.from(PanelState.remote(List.of())).state());
    }

    @Test
    void rejectsSelectorInjectionAndFormattingEvenAfterNormalization() {
        assertTrue(PanelProtocol.validName("小星_1"));
        for (String name : List.of("", "all", "ＡＬＬ", "A,B", "A，B", "A {stop}", "A｛stop｝",
                "a/b", "a\nb", "a\u202eb", "a\u00a7b", "a\ud800b", "a b")) {
            assertFalse(PanelProtocol.validName(name));
            assertNull(decode(entry(name, "idle")));
        }
        for (String status : List.of("ok\nbad", "§cBad", "hi\u202ehere", "hi\u2028here"))
            assertNull(decode(entry("Nova", status)));
    }

    @Test
    void rejectsUnboundedOrMalformedUpdates() {
        assertNotNull(decode(entry("a".repeat(64), "x".repeat(256))));
        assertNull(decode(entry("a".repeat(65), "ok")));
        assertNull(decode(entry("Nova", "x".repeat(257))));
        assertNull(decode(entry("Nova", "ok").writeByte(1)));
        assertNull(decode(buffer().writeByte(1).writeByte(1)));
        assertNull(decode(buffer().writeByte(1).writeByte(255)));
        var tooMany = java.util.Collections.nCopies(256, ONE);
        assertNull(PanelProtocol.Update.from(PanelState.remote(tooMany)).state());
    }

    @Test
    void rejectsInvalidOnlineFlagAndDrainsMalformedPayloads() {
        var invalidFlag = entry("Nova", "ok");
        invalidFlag.setByte(invalidFlag.writerIndex() - 2, 2);
        assertNull(decode(invalidFlag));
        assertEquals(0, invalidFlag.readableBytes());

        var alert = entry("Nova", "ok");
        alert.setByte(alert.writerIndex() - 1, 2);
        assertNull(decode(alert));

        var unsupported = entry("Nova", "ok").setByte(0, 1);
        assertNull(decode(unsupported));
        assertEquals(0, unsupported.readableBytes());

        // The declared name length exceeds the remaining bytes, so readUtf throws.
        var truncated = entry("Nova", "ok").setByte(2, 32);
        assertNull(decode(truncated));
        assertEquals(0, truncated.readableBytes());
    }

    private static FriendlyByteBuf buffer() {
        return new FriendlyByteBuf(Unpooled.buffer());
    }

    private static FriendlyByteBuf entry(String name, String status) {
        var buf = buffer();
        buf.writeByte(2).writeByte(1);
        buf.writeUtf(name);
        buf.writeUtf(status);
        buf.writeBoolean(false).writeBoolean(false);
        return buf;
    }

    private static PanelState decode(FriendlyByteBuf buf) {
        return PanelProtocol.Update.CODEC.decode(buf).state();
    }
}
