package dev.minebot.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.mojang.brigadier.builder.ArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import dev.minebot.bot.SurvivalRestore;
import dev.minebot.command.GameModeTargets;
import java.util.Collection;
import java.util.List;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.commands.arguments.GameModeArgument;
import net.minecraft.commands.arguments.UuidArgument;
import net.minecraft.commands.arguments.selector.EntitySelector;
import net.minecraft.network.chat.Component;
import net.minecraft.server.commands.GameModeCommand;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.GameType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

@Mixin(GameModeCommand.class)
abstract class GameModeHook {
    @Shadow private static int setMode(CommandContext<CommandSourceStack> ctx, Collection<ServerPlayer> players,
                                       GameType mode) { throw new AssertionError(); }

    // EntityArgument.players() rejects UUIDs as possible non-players before findPlayers can run.
    // Keep that selector restriction and give UUIDs their own strictly player-only lookup.
    @ModifyExpressionValue(method = "register", at = @At(value = "INVOKE", ordinal = 0, remap = false,
            target = "Lcom/mojang/brigadier/builder/RequiredArgumentBuilder;executes(Lcom/mojang/brigadier/Command;)Lcom/mojang/brigadier/builder/ArgumentBuilder;"))
    private static ArgumentBuilder<CommandSourceStack, ?> minebot$uuid(ArgumentBuilder<CommandSourceStack, ?> node) {
        return node.then(Commands.argument("targetUUID", UuidArgument.uuid())
                .suggests(GameModeTargets.suggestions()).executes(ctx -> {
                    var id = UuidArgument.getUuid(ctx, "targetUUID");
                    var player = ctx.getSource().getServer().getPlayerList().getPlayer(id);
                    if (player == null) throw EntityArgument.NO_PLAYERS_FOUND.create();
                    return setMode(ctx, List.of(player), GameModeArgument.getGameMode(ctx, "gamemode"));
                }));
    }

    // Decorate only the target node. Keep the original permission predicate, parser and self command.
    @ModifyExpressionValue(method = "register", at = @At(value = "INVOKE", ordinal = 1, remap = false,
            target = "Lcom/mojang/brigadier/builder/RequiredArgumentBuilder;executes(Lcom/mojang/brigadier/Command;)Lcom/mojang/brigadier/builder/ArgumentBuilder;"))
    private static ArgumentBuilder<CommandSourceStack, ?> minebot$targets(ArgumentBuilder<CommandSourceStack, ?> node) {
        var original = node.getCommand();
        return node.executes(ctx -> {
            var selector = ctx.getArgument("target", EntitySelector.class);
            var name = ((SelectorName) selector).minebot$playerName();
            if (name == null || selector.usesSelector()) return original.run(ctx);
            var mode = GameModeArgument.getGameMode(ctx, "gamemode");
            var alias = GameModeTargets.resolve(ctx.getSource(), name, mode);
            return alias == null ? original.run(ctx) : setMode(ctx, List.of(alias), mode);
        });
    }

    @ModifyVariable(method = "setMode", at = @At("HEAD"), argsOnly = true)
    private static Collection<ServerPlayer> minebot$playable(Collection<ServerPlayer> players,
            CommandContext<CommandSourceStack> ctx, Collection<ServerPlayer> original, GameType mode) {
        if (mode != GameType.SPECTATOR) return players;
        var allowed = players.stream().filter(player -> !SurvivalRestore.managed(player)).toList();
        int skipped = players.size() - allowed.size();
        if (skipped == 0) return players;
        if (players.size() == 1) ctx.getSource().sendFailure(Component.literal("伙伴不能进入旁观模式"));
        else ctx.getSource().sendSuccess(() -> Component.literal("已跳过 " + skipped + " 位伙伴，伙伴不能进入旁观模式"), false);
        return allowed;
    }
}
