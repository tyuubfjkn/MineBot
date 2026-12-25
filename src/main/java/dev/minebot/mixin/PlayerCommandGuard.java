package dev.minebot.mixin;

import carpet.commands.PlayerCommand;
import com.mojang.brigadier.context.CommandContext;
import dev.minebot.MineBot;
import dev.minebot.carpet.CarpetBody;
import java.util.Locale;
import java.util.UUID;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.arguments.StringArgument;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = PlayerCommand.class, remap = false)
abstract class PlayerCommandGuard {
    @Inject(method = "cantManipulate", at = @At("HEAD"), cancellable = true)
    private static void minebot$protect(CommandContext<CommandSourceStack> context, CallbackInfoReturnable<Boolean> result) {
        var server = context.getSource().getServer();
        var target = server.getPlayerList().getPlayerByName(StringArgument.getString(context, "player"));
        if (CarpetBody.fake(target) && target.getUUID().version() == 8 && CarpetBody.reserved(target.nameAndId().name()))
            result.setReturnValue(true);
    }

    @Inject(method = "cantSpawn", at = @At("HEAD"), cancellable = true)
    private static void minebot$protectOffline(CommandContext<CommandSourceStack> context, CallbackInfoReturnable<Boolean> result) {
        var server = context.getSource().getServer();
        String name = StringArgument.getString(context, "player");
        // OldUsersConverter treats inputs longer than a login name as UUIDs.
        if (name.length() > 16) {
            try {
                if (UUID.fromString(name).version() == 8) result.setReturnValue(true);
            } catch (IllegalArgumentException ignored) {
                // Not a UUID. Let Carpet apply its own validation.
            }
            return;
        }
        if (CarpetBody.reserved(name) && MineBot.sessions(server).map(m -> m.registry().reserves(name)).orElse(false)) {
            result.setReturnValue(true);
            return;
        }
        // Cached profiles survive removal, failed registration, and configuration changes.
        if (server.services().nameToIdCache() instanceof CachedProfiles cache) {
            var entry = cache.minebot$names().get(name.toLowerCase(Locale.ROOT));
            if (entry instanceof CachedIdentity profile && profile.minebot$identity().id().version() == 8)
                result.setReturnValue(true);
        } else if (CarpetBody.reserved(name)) {
            result.setReturnValue(true);
        }
    }
}
