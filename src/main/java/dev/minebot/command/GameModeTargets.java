package dev.minebot.command;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.exceptions.SimpleCommandExceptionType;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import dev.minebot.bot.SurvivalRestore;
import java.util.ArrayList;
import java.util.Collection;
import java.util.concurrent.CompletableFuture;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.GameType;

/** Resolve against the current admitted entity on each execution, never a cached suggestion. */
public final class GameModeTargets {
    private GameModeTargets() {}

    public static ServerPlayer resolve(CommandSourceStack source, String name, GameType mode)
            throws CommandSyntaxException {
        var players = source.getServer().getPlayerList();
        var matches = new ArrayList<ServerPlayer>();
        for (var player : players.getPlayers()) {
            if (SurvivalRestore.managed(player) && name.equalsIgnoreCase(player.getDisplayName().getString()))
                matches.add(player);
        }
        if (matches.isEmpty()) return null;
        var profile = players.getPlayerByName(name);
        if (profile != null && !matches.contains(profile)) matches.add(profile);
        if (matches.size() == 1) return profile == null ? matches.getFirst() : null;

        var error = Component.literal("目标重名，请点选唯一目标");
        for (var player : matches) {
            String command = "/gamemode " + mode.getName() + " " + player.getUUID();
            error.append(Component.literal("\n" + label(player) + " " + player.getUUID())
                    .withStyle(style -> style.withUnderlined(true).withClickEvent(new ClickEvent.SuggestCommand(command))));
        }
        throw new SimpleCommandExceptionType(error).create();
    }

    private static String label(ServerPlayer player) {
        return (SurvivalRestore.managed(player) ? "伙伴 " : "玩家 ") + player.getDisplayName().getString()
                + " (" + player.nameAndId().name() + ")";
    }

    public static SuggestionProvider<CommandSourceStack> suggestions() {
        return CommandArguments.gameModeTargets();
    }

    static CompletableFuture<Suggestions> suggest(MinecraftServer server, Collection<String> visible,
            SuggestionsBuilder builder) {
        var prefix = builder.getRemaining();
        if (prefix.startsWith("@") || !server.isSameThread()) return builder.buildFuture();
        for (var player : server.getPlayerList().getPlayers()) {
            if (!SurvivalRestore.managed(player) || !visible.contains(player.nameAndId().name())) continue;
            var alias = player.getDisplayName().getString();
            var id = player.getUUID().toString();
            if (alias.regionMatches(true, 0, prefix, 0, prefix.length()) || id.startsWith(prefix))
                builder.suggest(id, Component.literal(label(player)));
        }
        return builder.buildFuture();
    }
}
