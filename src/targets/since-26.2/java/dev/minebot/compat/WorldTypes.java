package dev.minebot.compat;

import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.SpeleothemBlock;

final class WorldTypes {
    private WorldTypes() {}

    static boolean isSpeleothem(Block block) { return block instanceof SpeleothemBlock; }
    static EntityType<Display.TextDisplay> textDisplay() { return EntityTypes.TEXT_DISPLAY; }
}
