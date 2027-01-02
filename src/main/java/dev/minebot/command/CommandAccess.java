package dev.minebot.command;

import dev.minebot.bot.CompanionModes;

import dev.minebot.MineBot;
import dev.minebot.bot.BotRegistry;
import dev.minebot.carpet.CarpetBody;
import dev.minebot.mixin.ListenerConnection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.PermissionLevel;
import net.minecraft.server.players.NameAndId;
import net.minecraft.world.entity.Entity;

/** Live authority. Never trust chat text, the apparent /execute entity or a remote client panel. */
public final class CommandAccess {
    private CommandAccess() {}

    static boolean directConsole(CommandSourceStack stack) {
        var server = stack.getServer();
        return server.isDedicatedServer() && stack.getEntity() == null && stack.withSource(server) == stack;
    }

    public static boolean eligible(ServerPlayer player) {
        return player != null && !player.isRemoved() && player.isAlive() && present(player);
    }

    /** After twenty ticks vanilla removes the corpse but leaves the player and connection in the list. */
    public static boolean retainedEntity(ServerPlayer player) {
        return !player.isRemoved() || player.getRemovalReason() == Entity.RemovalReason.KILLED && player.isDeadOrDying();
    }

    /** Death can retain a verified connection. Only eligible() grants control. */
    public static boolean present(ServerPlayer player) {
        if (player == null || CarpetBody.fake(player) || !retainedEntity(player) || player.hasDisconnected()
                || !CompanionModes.ownerAllowed(player) || player.connection == null || player.connection.player != player
                || !player.connection.isAcceptingMessages()) return false;
        var server = player.level().getServer();
        if (!server.isSameThread() || server.getPlayerList().getPlayer(player.getUUID()) != player) return false;
        if (MineBot.integrated(server)) return MineBot.localPresent(player);
        var connection = ((ListenerConnection) player.connection).minebot$connection();
        if (!server.usesAuthentication() || !server.isUsingWhitelist()
                || CarpetBody.fakeConnection(connection) || connection.isMemoryConnection()
                || !connection.isConnected()) return false;
        return admitted(player);
    }

    /** Binding lifetime checks never grant permission to send a command. */
    public static boolean admitted(ServerPlayer player) {
        var server = player.level().getServer();
        var players = server.getPlayerList();
        return server.usesAuthentication() && server.isUsingWhitelist()
                && players.isWhiteListed(player.nameAndId()) && !players.getBans().isBanned(player.nameAndId());
    }

    static boolean administrator(ServerPlayer player, BotRegistry registry) {
        if (player == null) return false;
        var server = player.level().getServer();
        if (MineBot.integrated(server)) return MineBot.localOwner(player);
        return server.getProfilePermissions(player.nameAndId()).level().isEqualOrHigherThan(PermissionLevel.ADMINS)
                || registry != null && registry.limitAdministrator(player.getUUID());
    }

    private static Map<UUID, NameAndId> accounts(MinecraftServer server) {
        var accounts = new LinkedHashMap<UUID, NameAndId>();
        var players = server.getPlayerList();
        if (!MineBot.integrated(server)) {
            for (var entry : players.getWhiteList().getEntries()) remember(accounts, entry.getUser());
            for (var entry : players.getOps().getEntries()) remember(accounts, entry.getUser());
        }
        for (var player : players.getPlayers()) {
            if (!CarpetBody.fake(player) && (!MineBot.integrated(server) || MineBot.localOwner(player)))
                remember(accounts, player.nameAndId());
        }
        return accounts;
    }

    private static void remember(Map<UUID, NameAndId> accounts, NameAndId value) {
        if (value != null) accounts.put(value.id(), value);
    }

    static List<String> names(MinecraftServer server) {
        return accounts(server).values().stream().map(NameAndId::name).toList();
    }

    static UUID subject(MinecraftServer server, BotRegistry registry, String selector) {
        if (selector.length() == 36) {
            UUID id = UUID.fromString(selector);
            if (accounts(server).containsKey(id)
                    || !MineBot.integrated(server) && registry != null && registry.knownOwner(id)) return id;
        } else {
            var matches = accounts(server).values().stream()
                    .filter(a -> a.name().equalsIgnoreCase(selector)).toList();
            if (matches.size() == 1) return matches.getFirst().id();
        }
        throw new IllegalArgumentException("Use an unambiguous player name or a known player UUID.");
    }
}
