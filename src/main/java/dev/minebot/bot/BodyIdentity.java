package dev.minebot.bot;

import dev.minebot.MineBot;
import dev.minebot.bot.BotRegistry.Binding;
import dev.minebot.bot.BotRegistry.Verdict;
import dev.minebot.carpet.CarpetBody;
import dev.minebot.compat.WorldApi;
import dev.minebot.mixin.CachedProfiles;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.players.NameAndId;
import net.minecraft.world.level.storage.LevelResource;

/** Startup validates on the loader thread. After attach only in-memory checks run in registry calls. */
final class BodyIdentity implements BotRegistry.IdentityGuard {
    private final Path world;
    private final Set<String> departed = new HashSet<>();
    private final Set<UUID> claimed = new HashSet<>();
    private MinecraftServer server;

    BodyIdentity(Path world) { this.world = world; }

    void attach(MinecraftServer server) { this.server = server; }

    void remember(NameAndId profile) {
        departed.add(BotRegistry.key(profile.name()));
        claimed.add(profile.id());
    }

    static boolean synthetic(Binding binding) {
        UUID id = binding.id().value();
        UUID body = new UUID((id.getMostSignificantBits() & ~0xf000L) | 0x8000L, id.getLeastSignificantBits());
        return id.variant() == 2 && body.equals(binding.body()) && CarpetBody.reserved(binding.name());
    }

    /** IO worker only. Vanilla also checks name-based legacy stats when constructing a player. */
    static boolean unused(Path world, Binding b) {
        String uuid = b.body().toString();
        Path stats = world.resolve(WorldApi.directory(LevelResource.PLAYER_STATS_DIR));
        for (String dir : new String[]{WorldApi.directory(LevelResource.PLAYER_DATA_DIR),
                WorldApi.directory(LevelResource.PLAYER_OLD_DATA_DIR), "playerdata"}) {
            for (String extension : new String[]{".dat", ".dat_old"}) {
                if (!absent(world.resolve(dir).resolve(uuid + extension))) return false;
            }
        }
        return absent(stats.resolve(uuid + ".json")) && absent(stats.resolve(b.name() + ".json"))
                && absent(world.resolve(WorldApi.directory(LevelResource.PLAYER_ADVANCEMENTS_DIR)).resolve(uuid + ".json"));
    }

    private static boolean absent(Path file) {
        return Files.notExists(file, LinkOption.NOFOLLOW_LINKS);
    }

    @Override public Verdict check(Binding b, String alias) {
        if (server != null && !server.isSameThread()) return Verdict.UNKNOWN;
        if (!synthetic(b) || claimed.contains(b.body()) || departed.contains(BotRegistry.key(b.name()))
                || departed.contains(BotRegistry.key(alias))) return Verdict.CONFLICT;
        if (server == null) return new BodySave(world, b).available() ? Verdict.VERIFIED : Verdict.UNKNOWN;
        if (MineBot.integrated(server)) {
            var owner = server.getPlayerList().getPlayer(b.owner());
            if (owner == null || !MineBot.localOwner(owner)) return Verdict.UNKNOWN;
        } else if (!server.usesAuthentication() || !server.isUsingWhitelist()) return Verdict.UNKNOWN;
        var players = server.getPlayerList();
        for (var p : players.getPlayers()) {
            if (conflict(p.nameAndId(), b, alias) && !CarpetBody.matches(p, b)) return Verdict.CONFLICT;
        }
        for (var row : players.getWhiteList().getEntries())
            if (conflict(row.getUser(), b, alias)) return Verdict.CONFLICT;
        for (var row : players.getOps().getEntries())
            if (conflict(row.getUser(), b, alias)) return Verdict.CONFLICT;
        for (var row : players.getBans().getEntries())
            if (conflict(row.getUser(), b, alias)) return Verdict.CONFLICT;
        var cache = server.services().nameToIdCache();
        if (cache instanceof CachedProfiles cached) {
            Object id = cached.minebot$ids().get(b.body());
            if (cached.minebot$names().get(BotRegistry.key(b.name())) != id) return Verdict.CONFLICT;
            Object name = cached.minebot$names().get(BotRegistry.key(alias));
            if (name != null && name != id) return Verdict.CONFLICT;
        } else if (server.services().profileRepository() != null) {
            return Verdict.UNKNOWN;
        }
        return cache.get(b.body()).filter(entry -> !entry.name().equals(b.name())).isPresent()
                ? Verdict.CONFLICT : Verdict.VERIFIED;
    }

    static boolean conflict(NameAndId player, Binding b, String alias) {
        return player == null || player.id().equals(b.body()) || sameName(player.name(), b.name())
                || sameName(player.name(), alias);
    }

    private static boolean sameName(String first, String second) {
        return first.equalsIgnoreCase(second) || BotRegistry.key(first).equals(BotRegistry.key(second));
    }
}
