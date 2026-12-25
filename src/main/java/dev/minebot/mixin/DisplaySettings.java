package dev.minebot.mixin;

import net.minecraft.world.entity.Display;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(Display.class)
public interface DisplaySettings {
    @Invoker("setBillboardConstraints") void minebot$billboard(Display.BillboardConstraints mode);
}
