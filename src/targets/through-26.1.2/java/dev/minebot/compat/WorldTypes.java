package dev.minebot.compat;

import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.PointedDripstoneBlock;

final class WorldTypes {
    private WorldTypes() {}

    static boolean isSpeleothem(Block block) { return block instanceof PointedDripstoneBlock; }
    static EntityType<Display.TextDisplay> textDisplay() { return EntityType.TEXT_DISPLAY; }
}
