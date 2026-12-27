package dev.minebot.command;

import dev.minebot.carpet.CarpetBody;
import net.minecraft.server.players.NameAndId;

/** Both permission checks can run before a companion has a player entity. */
public final class CompanionPermissions {
    private CompanionPermissions() {}

    public static boolean restricted(boolean integrated, NameAndId profile) {
        return integrated && profile.id().version() == 8 && CarpetBody.reserved(profile.name());
    }
}
