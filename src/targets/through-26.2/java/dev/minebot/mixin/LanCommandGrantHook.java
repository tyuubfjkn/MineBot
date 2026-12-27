package dev.minebot.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import dev.minebot.command.CompanionPermissions;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.server.players.NameAndId;
import net.minecraft.server.players.PlayerList;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Change only the global LAN grant. Explicit ops must remain visible to CarpetBody.ordinary. */
@Mixin(PlayerList.class)
abstract class LanCommandGrantHook {
    @ModifyExpressionValue(method = "isOp(Lnet/minecraft/server/players/NameAndId;)Z",
            at = @At(value = "FIELD", target = "Lnet/minecraft/server/players/PlayerList;allowCommandsForAllPlayers:Z",
                    opcode = Opcodes.GETFIELD))
    private boolean minebot$lanGrant(boolean granted, NameAndId profile) {
        var players = (PlayerList) (Object) this;
        return granted && !CompanionPermissions.restricted(players.getServer() instanceof IntegratedServer, profile);
    }
}
