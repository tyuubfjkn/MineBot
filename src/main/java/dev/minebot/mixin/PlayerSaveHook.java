package dev.minebot.mixin;

import com.llamalad7.mixinextras.sugar.Local;
import dev.minebot.bot.SurvivalRestore;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.storage.PlayerDataStorage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(PlayerDataStorage.class)
abstract class PlayerSaveHook {
    @Inject(method = "save", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/nbt/NbtIo;writeCompressed(Lnet/minecraft/nbt/CompoundTag;Ljava/nio/file/Path;)V"))
    private void minebot$record(Player player, CallbackInfo ci, @Local CompoundTag output,
                                @Local ProblemReporter.ScopedCollector problems) {
        if (player instanceof ServerPlayer bot) SurvivalRestore.onSave(bot, output, problems);
    }
}
