package dev.minebot.mixin;

import net.minecraft.commands.arguments.selector.EntitySelector;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Only the vanilla parser decides whether the input was a literal player name. */
@Mixin(EntitySelector.class)
public interface SelectorName {
    @Accessor("playerName") String minebot$playerName();
}
