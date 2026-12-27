package dev.minebot.mixin;

import carpet.commands.PlayerCommand;
import com.mojang.brigadier.context.CommandContext;
import dev.minebot.MineBot;
import dev.minebot.carpet.CarpetBody;
import java.util.Locale;
import java.util.UUID;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.MinecraftServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = PlayerCommand.class, remap = false)
abstract class PlayerCommandGuard {
    @Inject(method = "cantManipulate(Lcom/mojang/brigadier/context/CommandContext;)Z",
            at = @At("HEAD"), cancellable = true)
    private static void minebot$protect(CommandContext<CommandSourceStack> context, CallbackInfoReturnable<Boolean> result) {
        var server = context.getSource().getServer();
        var target = server.getPlayerList().getPlayerByName(context.getArgument("player", String.class));
        if (CarpetBody.fake(target) && target.getUUID().version() == 8 && CarpetBody.reserved(target.nameAndId().name()))
            result.setReturnValue(true);
    }

    @Inject(method = "cantSpawn(Lcom/mojang/brigadier/context/CommandContext;)Z",
            at = @At("HEAD"), cancellable = true)
    private static void minebot$protectOffline(CommandContext<CommandSourceStack> context, CallbackInfoReturnable<Boolean> result) {
        var server = context.getSource().getServer();
        String name = context.getArgument("player", String.class);
        // OldUsersConverter treats inputs longer than a login name as UUIDs.
        if (name.length() > 16) {
            try {
                if (protectedBody(server, UUID.fromString(name))) result.setReturnValue(true);
            } catch (IllegalArgumentException ignored) {
                // Not a UUID. Let Carpet apply its own validation.
            }
            return;
        }
        // A singleplayer registration is lazy. Protect the namespace even before the first join.
        if (CarpetBody.reserved(name) && (server.getSingleplayerProfile() != null
                || MineBot.sessions(server).map(m -> m.registry().reserves(name)).orElse(false))) {
            result.setReturnValue(true);
            return;
        }
        // Cached profiles survive removal, failed registration, and configuration changes.
        if (server.services().nameToIdCache() instanceof CachedProfiles cache) {
            var entry = cache.minebot$names().get(name.toLowerCase(Locale.ROOT));
            if (entry instanceof CachedIdentity profile && protectedBody(server, profile.minebot$identity().id()))
                result.setReturnValue(true);
        } else if (CarpetBody.reserved(name)) {
            result.setReturnValue(true);
        }
    }

    private static boolean protectedBody(MinecraftServer server, UUID id) {
        if (id.version() != 8) return false;
        if (server.getSingleplayerProfile() != null) return true;
        if (MineBot.sessions(server).map(m -> m.registry().reserves(id)).orElse(false)) return true;
        // Only release a v8 selector if its cached identity is known to be outside our namespace.
        return server.services().nameToIdCache().get(id).map(p -> CarpetBody.reserved(p.name())).orElse(true);
    }
}
