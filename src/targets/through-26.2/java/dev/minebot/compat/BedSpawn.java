package dev.minebot.compat;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.attribute.EnvironmentAttributes;

public final class BedSpawn {
    private BedSpawn() {}

    public static boolean valid(ServerLevel level, BlockPos pos) {
        return WorldApi.isBed(level.getBlockState(pos).getBlock())
                && level.environmentAttributes().getValue(EnvironmentAttributes.BED_RULE, pos).canSetSpawn(level);
    }
}
