package dev.minebot.preview;

import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.level.storage.LevelResource;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Four independent clients. Only the seed creates a world. Rollback opens a copy of the original seed. */
public final class MigrationProbe implements ClientModInitializer {
    private static final String NAME = "MineBotMigration";
    private static final UUID HOST = UUID.fromString("00000000-0000-4000-8000-000000000971");
    private enum Step {
        TITLE, LOAD, FIRST, RENAME, MENU, ADD, SEED_DEFAULT, SEED_RAISED,
        QUOTA, REDUCED, DENIED, THAW, SECOND, SET_CONTEXT, RESTORED_CONTEXT, CHANGE, STATUS, LEAVE
    }
    private record Frame(MinecraftServer server, int tick, int online, boolean verified) {}
    private record SavedBinding(UUID registration, UUID body, UUID owner, String account) {}

    private final String phase = System.getProperty("minebot.migration.phase", "");
    private final boolean seed = phase.equals("seed"), upgrade = phase.equals("upgrade"), restart = phase.equals("restart");
    private final boolean sourcePhase = seed || phase.equals("rollback");
    private final String sourceVersion = System.getProperty("minebot.migration.sourceVersion", "0.5.0");
    private final boolean historical = sourceVersion.equals("0.2.0");
    private volatile Step step = Step.TITLE;
    private volatile Frame frame;
    private volatile String fault;
    private volatile boolean ended;
    private Path root, world, marker;
    private UUID first, second;
    private List<SavedBinding> original;
    private BlockPos point;
    private boolean verified;
    private long started;
    private int since;
    private String replies = "";

    @Override
    public void onInitializeClient() {
        if (!"migrate".equals(System.getProperty("minebot.probe"))) return;
        root = FabricLoader.getInstance().getGameDir().toAbsolutePath().normalize();
        if (!marked() || !(sourcePhase || upgrade || restart)) return;
        started = System.nanoTime();
        ClientReceiveMessageEvents.GAME.register((message, overlay) -> {
            if (world != null && !overlay) replies += "\n" + message.getString();
        });
        ServerTickEvents.END_SERVER_TICK.register(this::server);
        ClientTickEvents.END_CLIENT_TICK.register(this::client);
    }

    private boolean marked() {
        return Files.isRegularFile(root.resolve(".minebot-probe"), NOFOLLOW_LINKS);
    }

    private static void check(boolean ok, String reason) {
        if (!ok) throw new IllegalStateException(reason);
    }

    private void open(Minecraft mc) throws IOException {
        var version = FabricLoader.getInstance().getModContainer("minebot").orElseThrow()
                .getMetadata().getVersion().getFriendlyString();
        check(historical || sourceVersion.equals("0.3.0") || sourceVersion.equals("0.4.0") || sourceVersion.equals("0.5.0"),
                "unexpected source version " + sourceVersion);
        check(version.equals(sourcePhase ? sourceVersion : "0.6.0"), "unexpected MineBot version " + version);
        Path saves = mc.getLevelSource().getBaseDir().toAbsolutePath().normalize();
        check(marked() && mc.gameDirectory.toPath().toAbsolutePath().normalize().equals(root)
                && mc.level == null && !mc.hasSingleplayerServer() && saves.equals(root.resolve("saves"))
                && saves.toRealPath().equals(root.toRealPath().resolve("saves")), "unexpected instance");
        world = saves.resolve(NAME);
        marker = world.resolve(".minebot-migration");
        try (var entries = Files.list(saves)) {
            check(entries.limit(2).toList().equals(seed ? List.of() : List.of(world)), "isolated saves required");
        }
        mc.options.pauseOnLostFocus = false;
        advance(Step.LOAD);
        var flow = mc.createWorldOpenFlows();
        if (seed) {
            check(Files.notExists(world, NOFOLLOW_LINKS), "seed needs a fresh world");
            flow.createFreshLevel(NAME, ProbeApi.settings(NAME, false), new WorldOptions(2604001L, false, false),
                    registries -> registries.lookupOrThrow(Registries.WORLD_PRESET)
                            .getOrThrow(WorldPresets.FLAT).value().createWorldDimensions(), new TitleScreen());
        } else {
            try (var paths = Files.walk(world)) {
                check(paths.allMatch(p -> Files.isRegularFile(p, NOFOLLOW_LINKS) || Files.isDirectory(p, NOFOLLOW_LINKS)),
                        "unexpected link in snapshot");
            }
            check(world.toRealPath().equals(saves.toRealPath().resolve(NAME)), "unexpected snapshot path");
            var lines = text(marker, 255).lines().toList();
            check(lines.size() == 4 && lines.getFirst().equals(NAME), "wrong snapshot");
            first = UUID.fromString(lines.get(1));
            second = UUID.fromString(lines.get(2));
            check(first.version() == 8 && second.version() == 8 && !first.equals(second), "invalid seed identities");
            point = BlockPos.of(Long.parseLong(lines.get(3)));
            // Capture the copied registration and both logout receipts before any world startup hook can run.
            original = savedBindings();
            check(!original.isEmpty(), "incomplete copied logout");
            flow.openWorld(NAME, () -> fault = "open cancelled");
        }
    }

    private void advance(Step next) {
        started = System.nanoTime();
        since = frame == null ? 0 : frame.tick;
        replies = "";
        step = next;
    }

    private void send(Minecraft mc, Step next, String command) {
        advance(next);
        System.out.println("MIGRATION_PROBE " + phase + " /" + command);
        mc.getConnection().sendCommand(command);
    }

    private String bot(String action, String name) {
        if (!sourcePhase) return "minebot bot " + action + " " + name;
        if (historical) return "ai " + name + " {" + action + "}";
        return "minebot " + action + " " + name;
    }

    private void client(Minecraft mc) {
        if (ended) return;
        try {
            if (fault != null) throw new IllegalStateException(fault);
            check(System.nanoTime() - started < (frame == null ? 180L : 25L) * 1_000_000_000, "timeout " + replies);
            if (step == Step.TITLE) {
                if (ProbeApi.screen(mc) instanceof TitleScreen && !ProbeApi.hasOverlay(mc) && mc.isGameLoadFinished())
                    open(mc);
                return;
            }
            var f = frame;
            if (f == null || mc.player == null || mc.player.tickCount < 15 || mc.getConnection() == null) return;
            check(marked() && mc.getSingleplayerServer() == f.server && !f.server.isPublished()
                    && mc.getConnection().getConnection().isMemoryConnection() && mc.player.getUUID().equals(HOST),
                    "unexpected connection");
            if (step == Step.MENU) {
                var screen = ProbeApi.screen(mc);
                if (screen == null) return;
                boolean pause = screen instanceof PauseScreen;
                String label = pause ? "MineBot" : Component.translatable("minebot.add").getString();
                var button = screen.children().stream().filter(Button.class::isInstance).map(Button.class::cast)
                        .filter(b -> b.active && ProbeWidget.visible(b) && b.getMessage().getString().equals(label))
                        .findFirst();
                if (button.isEmpty()) return;
                if (!pause) advance(Step.ADD);
                ProbeWidget.press(button.get());
                return;
            }
            if (ProbeApi.screen(mc) != null) return;
            int age = f.tick - since;
            switch (step) {
                case LOAD -> {
                    check(f.server.getWorldPath(LevelResource.PLAYER_DATA_DIR).toAbsolutePath().normalize()
                            .equals(world.resolve(ProbeWorld.playerDataDirectory())), "unexpected player save path");
                    if (!seed) check(original.equals(savedBindings()), "startup changed companion binding");
                    send(mc, Step.FIRST, bot("join", seed ? "MineBot" : restart ? "Orion" : "Atlas"));
                }
                case FIRST -> {
                    if (f.online != 1 || age < 10) return;
                    if (seed) send(mc, Step.RENAME, historical ? "ai MineBot {rename Atlas}" : "minebot rename MineBot Atlas");
                    else if (sourcePhase && historical) send(mc, Step.SECOND, bot("join", "Nova"));
                    else send(mc, Step.QUOTA, sourcePhase ? "minebot limit" : "minebot bot status");
                }
                case RENAME -> {
                    if (!replies.contains("Companion name set to Atlas") || age < 12) return;
                    if (historical) {
                        advance(Step.MENU);
                        ProbeApi.show(mc, new PauseScreen(true));
                    } else {
                        send(mc, Step.SEED_DEFAULT, "minebot limit");
                    }
                }
                case SEED_DEFAULT -> {
                    if (replies.contains("Registered 1 / 1 · Frozen 0"))
                        send(mc, Step.SEED_RAISED, "minebot limit " + HOST + " 2");
                }
                case SEED_RAISED -> {
                    // 0.3.0 queues the new companion as part of successful registration.
                    if (replies.contains("Registered 1 / 2 · Frozen 0"))
                        send(mc, Step.SECOND, "minebot create Nova");
                }
                case ADD -> {
                    if (replies.contains("Nova registered")) send(mc, Step.SECOND, bot("join", "Nova"));
                }
                case QUOTA -> {
                    if (upgrade && historical) {
                        if (replies.contains("Registered 2 / 1 · Frozen 1"))
                            send(mc, Step.DENIED, bot("join", "Nova"));
                    } else if (replies.contains("Registered 2 / 2 · Frozen 0")) {
                        if (upgrade) send(mc, Step.REDUCED, "minebot admin limit " + HOST + " 1");
                        else send(mc, Step.SECOND, bot("join", "Nova"));
                    }
                }
                case REDUCED -> {
                    if (replies.contains("Registered 2 / 1 · Frozen 1"))
                        send(mc, Step.DENIED, bot("join", "Nova"));
                }
                case DENIED -> {
                    if (age >= 10 && f.online == 1 && replies.contains("Companion frozen"))
                        send(mc, Step.THAW, "minebot admin limit " + HOST + " 2");
                }
                case THAW -> {
                    if (age >= 15 && replies.contains("Registered 2 / 2 · Frozen 0"))
                        send(mc, Step.SECOND, bot("join", "Nova"));
                }
                case SECOND -> {
                    if (!f.verified) return;
                    if (seed && !historical && !replies.contains("Nova registered and queued to join")) return;
                    if (upgrade) send(mc, Step.SET_CONTEXT, "minebot context limit Atlas 24576");
                    else if (restart) send(mc, Step.RESTORED_CONTEXT, "minebot context status Orion");
                    else send(mc, Step.STATUS, bot("status", "all"));
                }
                case SET_CONTEXT -> {
                    if (replies.contains("Context limit 24576"))
                        send(mc, Step.CHANGE, "minebot bot rename Atlas Orion");
                }
                case RESTORED_CONTEXT -> {
                    if (replies.contains("Context limit 24576")) send(mc, Step.STATUS, bot("status", "all"));
                }
                case CHANGE -> {
                    if (replies.contains("Companion name set to Orion")) send(mc, Step.STATUS, bot("status", "all"));
                }
                case STATUS -> {
                    if (!replies.contains((sourcePhase ? "Atlas" : "Orion") + " is online")
                            || !replies.contains("Nova is online")) return;
                    if (!(sourcePhase && historical) && !replies.contains("Registered 2 / 2 · Frozen 0")) return;
                    send(mc, Step.LEAVE, bot("leave", "all"));
                }
                case LEAVE -> {
                    if (f.online != 0 || age < 10) return;
                    var saved = savedBindings();
                    if (saved.isEmpty()) return;
                    check(seed || original.equals(saved), "saved companion binding changed");
                    ended = true;
                    mc.disconnectFromWorld(ClientLevel.DEFAULT_QUIT_MESSAGE);
                    check(Files.isRegularFile(world.resolve("level.dat"), NOFOLLOW_LINKS), "world not saved");
                    check(saved.equals(savedBindings()), "shutdown changed companion binding");
                    if (seed) Files.write(marker, List.of(NAME, first.toString(), second.toString(),
                            Long.toString(point.asLong())), StandardOpenOption.CREATE_NEW);
                    System.out.println("MIGRATION_PROBE_PASS migrate " + phase + " first=" + first + " second=" + second);
                    mc.stop();
                }
                default -> throw new IllegalStateException("unexpected step");
            }
        } catch (Exception failure) {
            ended = true;
            System.out.println("MIGRATION_PROBE_FAIL migrate " + phase + " " + step + " " + failure);
            if (frame != null && mc.getSingleplayerServer() == frame.server && mc.level != null)
                mc.disconnectFromWorld(ClientLevel.DEFAULT_QUIT_MESSAGE);
            mc.stop();
        }
    }

    private static byte[] read(Path file, int limit) throws IOException {
        var parent = file.getParent();
        check(Files.isDirectory(parent, NOFOLLOW_LINKS) && parent.toRealPath().equals(parent.toRealPath(NOFOLLOW_LINKS))
                && Files.isRegularFile(file, NOFOLLOW_LINKS), "unexpected snapshot file");
        try (var input = Files.newInputStream(file, NOFOLLOW_LINKS)) {
            var bytes = input.readNBytes(limit + 1);
            check(bytes.length <= limit, "oversized snapshot file");
            return bytes;
        }
    }

    private static String text(Path file, int limit) throws IOException {
        return new String(read(file, limit), StandardCharsets.UTF_8);
    }

    /** Both registration schemas store the same four identity fields. Ignore mutable nicknames and limits. */
    private List<SavedBinding> savedBindings() throws IOException {
        var a = savedBinding(first);
        var b = savedBinding(second);
        if (a == null || b == null) return List.of();
        check(!a.registration().equals(b.registration()) && !a.account().equals(b.account()), "duplicate registration");
        var rows = JsonParser.parseString(text(world.resolve("minebot/local.json"), 65536))
                .getAsJsonObject().getAsJsonArray("bots");
        check(rows.size() == 2, "unexpected registration count");
        for (int i = 0; i < rows.size(); i++) {
            var row = rows.get(i).getAsJsonObject();
            var binding = new SavedBinding(UUID.fromString(row.get("id").getAsString()),
                    UUID.fromString(row.get("body").getAsString()), UUID.fromString(row.get("owner").getAsString()),
                    row.get("name").getAsString());
            check(NAME.equals(row.get("world").getAsString()) && binding.equals(i == 0 ? a : b),
                    "registration and logout disagree");
        }
        return List.of(a, b);
    }

    private SavedBinding savedBinding(UUID id) throws IOException {
        Path state = world.resolve("minebot").resolve(id + ".state");
        if (!Files.isRegularFile(state, NOFOLLOW_LINKS)) return null;
        String[] fields = text(state, 4096).split(" ", -1);
        if (fields.length < 7 || !fields[6].equals("LEFT")) return null;
        check(fields.length == 8 && fields[0].equals("v1") && fields[1].equals(NAME), "invalid logout receipt");
        var binding = new SavedBinding(UUID.fromString(fields[2]), UUID.fromString(fields[3]),
                UUID.fromString(fields[4]), fields[5]);
        check(binding.body().equals(id) && binding.owner().equals(HOST), "wrong saved companion binding");
        Path file = world.resolve(ProbeWorld.playerDataDirectory()).resolve(id + ".dat");
        try {
            var digest = MessageDigest.getInstance("SHA-256").digest(read(file, 16 << 20));
            check(fields[7].equals(HexFormat.of().formatHex(digest)), "mismatched logout");
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
        return binding;
    }

    private void server(MinecraftServer server) {
        Step current = step;
        if (ended || current == Step.TITLE || fault != null) return;
        try {
            var level = server.overworld();
            check(server.isSingleplayer() && !server.isPublished() && level.isFlat()
                    && server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize().equals(world)
                    && !server.getWorldData().isAllowCommands() && server.getSingleplayerProfile().id().equals(HOST)
                    && server.getSingleplayerProfile().name().equals("ProbeHost"), "unexpected world or host");
            var players = server.getPlayerList();
            var host = players.getPlayer(HOST);
            if (host == null) return;
            int online = players.getPlayers().size() - 1;
            boolean allowSecond = current == Step.SECOND || current == Step.CHANGE
                    || current == Step.SET_CONTEXT || current == Step.RESTORED_CONTEXT
                    || current == Step.STATUS || current == Step.LEAVE;
            check(online <= (current == Step.LOAD ? 0 : allowSecond ? 2 : 1), "unrequested join");
            for (var p : players.getPlayers()) {
                check(p.level() == level && p.isAlive() && p.gameMode() == GameType.SURVIVAL
                        && !players.isOp(p.nameAndId()), "unexpected player state");
                if (p == host) continue;
                UUID id = p.getUUID();
                check(id.version() == 8, "unexpected companion");
                if (seed && first == null && current == Step.FIRST) first = id;
                if (seed && second == null && current == Step.SECOND && !id.equals(first)) second = id;
                check(id.equals(first) || allowSecond && id.equals(second), "wrong companion " + id);
            }
            if (online == 2 && !verified) {
                var a = players.getPlayer(first);
                var b = players.getPlayer(second);
                if (seed) {
                    point = host.blockPosition().above(8);
                    check(level.isEmptyBlock(point) && host.getInventory().isEmpty() && a.getInventory().isEmpty()
                            && b.getInventory().isEmpty(), "unexpected initial state");
                } else {
                    inspect(host, a, b, restart);
                }
                if (seed || upgrade) {
                    host.getInventory().setItem(4, new ItemStack(Items.EMERALD, upgrade ? 6 : 3));
                    a.getInventory().setItem(3, new ItemStack(Items.DIAMOND, upgrade ? 11 : 7));
                    if (seed) b.getInventory().setItem(5, new ItemStack(Items.GOLD_INGOT, 13));
                    level.setBlockAndUpdate(point, (upgrade ? Blocks.IRON_BLOCK : Blocks.GOLD_BLOCK).defaultBlockState());
                    inspect(host, a, b, upgrade);
                }
                verified = true;
            }
            frame = new Frame(server, server.getTickCount(), online, verified);
        } catch (Exception error) {
            fault = "server " + error;
        }
    }

    private void inspect(ServerPlayer host, ServerPlayer a, ServerPlayer b, boolean changed) {
        check(host.level().isLoaded(point) && host.level().getBlockState(point)
                .is(changed ? Blocks.IRON_BLOCK : Blocks.GOLD_BLOCK), "world block mismatch");
        inventory(host, HOST, 4, Items.EMERALD, changed ? 6 : 3);
        inventory(a, first, 3, Items.DIAMOND, changed ? 11 : 7);
        inventory(b, second, 5, Items.GOLD_INGOT, 13);
        System.out.println("MIGRATION_PROBE " + phase + " " + (changed ? "iron emeralds=6 diamonds=11"
                : "gold emeralds=3 diamonds=7") + " ingots=13");
    }

    private static void inventory(ServerPlayer player, UUID expected, int slot, Item item, int count) {
        check(expected.equals(player.getUUID()), "wrong inventory owner " + expected);
        var items = player.getInventory();
        for (int i = 0; i < items.getContainerSize(); i++) {
            var stack = items.getItem(i);
            check(i == slot ? stack.is(item) && stack.getCount() == count : stack.isEmpty(),
                    "inventory mismatch for " + expected + " in slot " + i);
        }
    }
}
