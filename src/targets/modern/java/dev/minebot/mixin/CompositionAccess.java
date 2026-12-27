package dev.minebot.mixin;

import net.minecraft.client.KeyboardHandler;
import net.minecraft.client.input.PreeditEvent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(KeyboardHandler.class)
public interface CompositionAccess {
    @Accessor("lastPreeditEvent") void minebot$setPreedit(PreeditEvent event);
}
