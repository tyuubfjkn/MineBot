package dev.minebot.compat;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.AbstractBedBlock;

public final class BedSpawn {
    private BedSpawn() {}

    public static boolean valid(ServerLevel level, BlockPos pos) {
        return level.getBlockState(pos).getBlock() instanceof AbstractBedBlock bed
                && bed.getBedRule(level, pos).canSetSpawn(level);
    }
}
