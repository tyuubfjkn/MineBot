package dev.minebot.mixin;

import dev.minebot.carpet.CarpetBody;
import dev.minebot.display.CompanionName;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.ServerScoreboard;
import net.minecraft.world.scores.PlayerTeam;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** The real ADD packet evicts an old client's synthetic membership even on a same-tick removal. */
@Mixin(ServerScoreboard.class)
abstract class TeamAssignmentHook {
    @Shadow @Final private MinecraftServer server;

    @Inject(method = "addPlayerToTeam", at = @At("RETURN"))
    private void minebot$teamAssigned(String account, PlayerTeam team, CallbackInfoReturnable<Boolean> result) {
        if (!result.getReturnValueZ() || !CarpetBody.reserved(account) || server.getPlayerList() == null) return;
        var body = server.getPlayerList().getPlayerByName(account);
        if (body == null || body.getTeam() != team || !account.equals(body.getScoreboardName())) return;
        var name = ((CompanionName.Holder) body).minebot$name();
        if (name != null) name.realTeamAssigned();
    }
}
