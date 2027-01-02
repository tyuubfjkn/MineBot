package dev.minebot;

import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.animal.cow.Cow;
import net.minecraft.world.entity.animal.wolf.Wolf;
import net.minecraft.world.entity.monster.zombie.Zombie;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;

final class WorldTestTypes {
    static final boolean NATIVE_NAME_DISTANCE = false;

    private WorldTestTypes() {}

    static EntityType<Zombie> zombie() { return EntityType.ZOMBIE; }
    static EntityType<Cow> cow() { return EntityType.COW; }
    static EntityType<Wolf> wolf() { return EntityType.WOLF; }
    static Block redBed() { return Blocks.RED_BED; }
}
