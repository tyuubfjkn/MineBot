package dev.minebot.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.minebot.command.LocalOrder;
import dev.minebot.command.MineBotCommand;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.ParseBox;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

/** A function or a command using the host as its source is not a direct player order. */
@Mixin(ServerGamePacketListenerImpl.class)
abstract class HostPacketHook {
    @Shadow public ServerPlayer player;

    @WrapOperation(method = {"performUnsignedChatCommand", "performSignedChatCommand"}, require = 2,
            at = @At(value = "INVOKE", target = "Lnet/minecraft/commands/Commands;performCommand("
                    + "Lnet/minecraft/commands/CommandSourceStack;Lnet/minecraft/commands/ParseBox$Result;"
                    + "Ljava/lang/String;)V"))
    private void minebot$directPacket(CommandSourceStack source, ParseBox.Result parsed, String raw,
                                      Operation<Void> original) {
        if (player.connection != (Object) this || source.getPlayer() != player) {
            original.call(source, parsed, raw);
            return;
        }
        if (MineBotCommand.rejectMalformed(player, raw)) return;
        LocalOrder.fromPacket(player.getUUID(), raw, () -> original.call(source, parsed, raw));
    }
}
