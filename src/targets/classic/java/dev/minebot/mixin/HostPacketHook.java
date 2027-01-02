package dev.minebot.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.brigadier.ParseResults;
import dev.minebot.command.LocalOrder;
import dev.minebot.command.MineBotCommand;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

/** Only the packet listener's final dispatch can authorize a local order. */
@Mixin(ServerGamePacketListenerImpl.class)
abstract class HostPacketHook {
    @Shadow public ServerPlayer player;

    @WrapOperation(method = {
            "performUnsignedChatCommand(Ljava/lang/String;)V",
            "performSignedChatCommand(Lnet/minecraft/network/protocol/game/ServerboundChatCommandSignedPacket;"
                    + "Lnet/minecraft/network/chat/LastSeenMessages;)V"
    }, require = 2, at = @At(value = "INVOKE", target = "Lnet/minecraft/commands/Commands;performCommand("
            + "Lcom/mojang/brigadier/ParseResults;Ljava/lang/String;)V"))
    private void minebot$directPacket(Commands commands, ParseResults<CommandSourceStack> parsed, String raw,
                                      Operation<Void> original) {
        if (player.connection != (Object) this || parsed.getContext().getSource().getPlayer() != player) {
            original.call(commands, parsed, raw);
            return;
        }
        if (MineBotCommand.rejectMalformed(player, raw)) return;
        LocalOrder.fromPacket(player.getUUID(), raw, () -> original.call(commands, parsed, raw));
    }
}
