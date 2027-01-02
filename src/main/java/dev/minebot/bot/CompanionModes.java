package dev.minebot.bot;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.GameType;

/** A companion's abilities and the owner's right to issue orders are independent. */
public final class CompanionModes {
    private CompanionModes() {}

    public static boolean playable(GameType mode) {
        return mode == GameType.SURVIVAL || mode == GameType.CREATIVE || mode == GameType.ADVENTURE;
    }

    // GameType.byId would silently coerce unknown saved ids to survival.
    static boolean playableId(int id) {
        return id == GameType.SURVIVAL.getId() || id == GameType.CREATIVE.getId()
                || id == GameType.ADVENTURE.getId();
    }

    public static boolean ownerAllowed(ServerPlayer owner) {
        return !owner.isSpectator() || !owner.level().getServer().isHardcore();
    }
}
