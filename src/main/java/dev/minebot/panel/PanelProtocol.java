package dev.minebot.panel;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

public final class PanelProtocol {
    private static final int VERSION = 2;
    private static final int MAX_ENTRIES = 255, MAX_NAME = 64, MAX_STATUS = 256;

    private PanelProtocol() {}

    /** Both the per-connection receiver registration and subscription wait for this declaration. */
    public static void subscribe(Set<Identifier> declared, Runnable send) {
        if (declared.contains(Subscribe.TYPE.id())) send.run();
    }

    public static boolean validName(String name) {
        if (name == null || name.isEmpty() || name.length() > MAX_NAME) return false;
        var key = Normalizer.normalize(name, Normalizer.Form.NFKC);
        return key.length() <= MAX_NAME && !key.equalsIgnoreCase("all")
                && key.codePoints().allMatch(c -> Character.isLetterOrDigit(c) || c == '_' || c == '-' || c == '.');
    }

    private static boolean valid(PanelState.Entry entry) {
        return validName(entry.name()) && validStatus(entry.status());
    }

    private static boolean validStatus(String status) {
        return status != null && status.length() <= MAX_STATUS
                && status.codePoints().noneMatch(c -> c == '§' || c == 0xfffd || Character.isISOControl(c)
                        || Character.getType(c) == Character.FORMAT || Character.getType(c) == Character.SURROGATE
                        || Character.getType(c) == Character.LINE_SEPARATOR || Character.getType(c) == Character.PARAGRAPH_SEPARATOR);
    }

    /** No client-supplied owner, commands, settings or other parameters. */
    public enum Subscribe implements CustomPacketPayload {
        INSTANCE;
        public static final Type<Subscribe> TYPE = new Type<>(Identifier.parse("minebot:panel_subscribe_v" + VERSION));
        @Override public Type<Subscribe> type() { return TYPE; }
    }

    /** An empty update revokes the previous display. Host-only fields do not exist on the wire. */
    public record Update(List<PanelState.Entry> entries) implements CustomPacketPayload {
        public static final Type<Update> TYPE = new Type<>(Identifier.parse("minebot:panel_update_v" + VERSION));
        static final StreamCodec<FriendlyByteBuf, Update> CODEC = StreamCodec.ofMember(Update::write, Update::read);
        static final Update CLEAR = new Update(List.of());

        public Update {
            entries = entries.size() <= MAX_ENTRIES && entries.stream().allMatch(PanelProtocol::valid)
                    ? List.copyOf(entries) : List.of();
        }

        @Override public Type<Update> type() { return TYPE; }

        static Update from(PanelState state) {
            if (state == null || state.host()) return CLEAR;
            // A chat-only alias must not remove a member from the count or hide the emergency stop.
            return new Update(state.entries().stream().map(e -> valid(e) ? e : new PanelState.Entry(
                    validName(e.name()) ? e.name() : "-", validStatus(e.status()) ? e.status() : "Use /minebot bot status",
                    e.online(), e.alert())).toList());
        }

        public PanelState state() {
            return entries.isEmpty() ? null : PanelState.remote(entries);
        }

        private void write(FriendlyByteBuf buf) {
            buf.writeByte(VERSION).writeByte(entries.size());
            for (var entry : entries) {
                buf.writeUtf(entry.name(), MAX_NAME);
                buf.writeUtf(entry.status(), MAX_STATUS);
                buf.writeBoolean(entry.online());
                buf.writeBoolean(entry.alert());
            }
        }

        private static Update read(FriendlyByteBuf buf) {
            try {
                if (buf.readUnsignedByte() != VERSION) return CLEAR;
                int count = buf.readUnsignedByte();
                if (count > MAX_ENTRIES) return CLEAR;
                var entries = new ArrayList<PanelState.Entry>(count);
                for (int i = 0; i < count; i++) {
                    var name = buf.readUtf(MAX_NAME);
                    var status = buf.readUtf(MAX_STATUS);
                    int online = buf.readUnsignedByte();
                    int alert = buf.readUnsignedByte();
                    if (online > 1 || alert > 1) return CLEAR;
                    entries.add(new PanelState.Entry(name, status, online == 1, alert == 1));
                }
                return buf.isReadable() ? CLEAR : new Update(entries);
            } catch (RuntimeException malformed) {
                // Includes malformed VarInts, truncated strings and excessive UTF lengths.
                return CLEAR;
            } finally {
                buf.skipBytes(buf.readableBytes());
            }
        }
    }
}
