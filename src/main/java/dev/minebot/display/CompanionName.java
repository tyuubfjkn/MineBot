package dev.minebot.display;

import dev.minebot.compat.NativeNameTag;
import java.util.function.Supplier;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket;
import net.minecraft.server.level.ServerPlayer;

/** Attached to one admitted entity only. No name, UUID or connection based substitution. */
public final class CompanionName {
    public interface Holder {
        CompanionName minebot$name();
        void minebot$setName(CompanionName name);
    }

    private Supplier<String> read;
    private final ServerPlayer body;
    private final NativeNameTag nativeTag;
    private Component current;
    private Component sent;

    public CompanionName(ServerPlayer body, Supplier<String> read) {
        this.body = body;
        this.read = read;
        sent = current = Component.literal(read.get());
        nativeTag = new NativeNameTag(body);
        ((Holder) body).minebot$setName(this);
    }

    /** Vanilla can announce death or disconnect between two display ticks. */
    public Component display() {
        if (read != null && body.level().getServer().isSameThread()) {
            try {
                var name = read.get();
                if (!current.getString().equals(name)) current = Component.literal(name);
            } catch (IllegalArgumentException retired) {
                // A revoked binding must not resolve a different body's name.
            }
        }
        return current;
    }

    public void detach() {
        read = null;
        nativeTag.clear();
    }

    public void realTeamAssigned() { nativeTag.clear(); }

    public static void tracking(ServerPlayer body, ServerPlayer viewer, boolean start) {
        var name = ((Holder) body).minebot$name();
        if (name != null && name.read != null) name.nativeTag.tracking(viewer, start);
    }

    static boolean visible(ServerPlayer body) {
        return ((Holder) body).minebot$name().nativeTag.available();
    }

    static String sync(ServerPlayer body) {
        var name = ((Holder) body).minebot$name();
        name.nativeTag.sync();
        var current = name.display();
        if (current != name.sent) {
            name.sent = current;
            body.level().getServer().getPlayerList().broadcastAll(new ClientboundPlayerInfoUpdatePacket(
                    ClientboundPlayerInfoUpdatePacket.Action.UPDATE_DISPLAY_NAME, body));
        }
        return current.getString();
    }
}
