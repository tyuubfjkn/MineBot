package dev.minebot.preview;

import com.mojang.brigadier.StringReader;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.level.storage.LevelResource;

/** Opt-in chat completion and command packet checks on a private, disposable survival connection. */
public final class CommandProbe implements ClientModInitializer {
    private static final String NAME = "MineBotTab";
    private static final String[] EMPTY = "help join create status skin work model limit".split(" ");
    private static final String[] FULL = ("help join talk status stop follow wait return retreat resume "
            + "leave rename resetname skin mine deliver bridge confirm work model limit").split(" ");
    private record Step(String label, BooleanSupplier done) {}
    private final ArrayDeque<Step> steps = new ArrayDeque<>();
    private Path root, world;
    private MinecraftServer target;
    private UUID owner;
    private CompletableFuture<?> pending;
    private String replies = "";
    private long started;
    private boolean sent, ended;
    private Object followTicket; // Server thread only.

    @Override
    public void onInitializeClient() {
        if (!"tab".equals(System.getProperty("minebot.probe"))) return;
        root = FabricLoader.getInstance().getGameDir().toAbsolutePath().normalize();
        if (!marked()) return;
        started = System.nanoTime();
        ClientReceiveMessageEvents.GAME.register((message, overlay) -> {
            if (target != null && !overlay && sent) replies += "\n" + message.getString();
        });
        ClientTickEvents.END_CLIENT_TICK.register(this::tick);
    }

    private boolean marked() {
        return Files.isRegularFile(root.resolve(".minebot-probe"), LinkOption.NOFOLLOW_LINKS);
    }

    private static final class ProbeFailure extends RuntimeException {
        ProbeFailure(String reason) { super(reason); }
    }

    private static void check(boolean ok, String reason) {
        if (!ok) throw new ProbeFailure(reason);
    }

    private void create(Minecraft mc) throws IOException {
        Path saves = mc.getLevelSource().getBaseDir().toAbsolutePath().normalize();
        check(marked() && mc.gameDirectory.toPath().toAbsolutePath().normalize().equals(root)
                && mc.level == null && !mc.hasSingleplayerServer() && saves.equals(root.resolve("saves"))
                && saves.toRealPath().equals(root.toRealPath().resolve("saves")), "unexpected game directory");
        try (var entries = Files.list(saves)) {
            check(entries.findAny().isEmpty(), "empty saves directory required");
        }
        world = saves.resolve(NAME);
        check(Files.notExists(world, LinkOption.NOFOLLOW_LINKS), "new world required");
        mc.options.pauseOnLostFocus = false;
        mc.createWorldOpenFlows().createFreshLevel(NAME, ProbeApi.settings(NAME, false),
                new WorldOptions(2604001L, false, false), registries -> registries.lookupOrThrow(Registries.WORLD_PRESET)
                        .getOrThrow(WorldPresets.FLAT).value().createWorldDimensions(), new TitleScreen());
    }

    private void tick(Minecraft mc) {
        if (ended) return;
        String result = "TAB_PROBE_PASS tab";
        try {
            check(System.nanoTime() - started < (target == null ? 180L : 20L) * 1_000_000_000, "timeout");
            if (world == null) {
                if (ProbeApi.screen(mc) instanceof TitleScreen && !ProbeApi.hasOverlay(mc) && mc.isGameLoadFinished())
                    create(mc);
                return;
            }
            if (mc.player == null || mc.player.tickCount < 15 || ProbeApi.screen(mc) != null) return;
            var server = mc.getSingleplayerServer();
            check(marked() && server != null && !server.isPublished() && mc.getConnection() != null
                    && mc.getConnection().getConnection().isMemoryConnection()
                    && (target == null || target == server), "unexpected connection");
            if (target == null) {
                check(world.toRealPath().equals(root.toRealPath().resolve("saves").resolve(NAME)), "unexpected path");
                target = server;
                owner = mc.player.getUUID();
                suite(mc, mc.player.getGameProfile().name());
                started = System.nanoTime();
            }
            if (!steps.getFirst().done.getAsBoolean()) return;
            steps.removeFirst();
            sent = false;
            pending = null;
            started = System.nanoTime();
            if (!steps.isEmpty()) return;
        } catch (Exception failure) {
            var cause = failure.getCause() == null ? failure : failure.getCause();
            result = "TAB_PROBE_FAIL tab " + (steps.isEmpty() ? "startup" : steps.getFirst().label)
                    + " " + (cause instanceof ProbeFailure ? cause.getMessage() : cause.getClass().getSimpleName());
        }
        ended = true;
        if (target != null && mc.getSingleplayerServer() == target && mc.level != null)
            mc.disconnectFromWorld(ClientLevel.DEFAULT_QUIT_MESSAGE);
        System.out.println(result);
        mc.stop();
    }

    private void suite(Minecraft mc, String host) {
        server("host", () -> host());
        tab(mc, "", EMPTY);
        tab(mc, "ta");
        tab(mc, "cr", "create");
        tab(mc, "help ", EMPTY);
        tab(mc, "talk ");
        tab(mc, "join ", "MineBot");
        tab(mc, "model ", "setup", "status", "test", "interval", "limit", "off");
        tab(mc, "work ", "preview", "confirm", "status", "off");
        tab(mc, "skin ", "list");
        tab(mc, "limit ", host);
        tab(mc, "limit " + host + " ", "0", "1", "2", "255", "reset");
        send(mc, "status", "No registered companions");
        send(mc, "limit", "Registered 0 / 1");
        server("empty queries", () -> check(target.getPlayerList().getPlayers().size() == 1
                && Files.notExists(world.resolve("minebot/local.json")), "query registered a companion"));
        send(mc, "limit " + host + " 2", "Registered 0 / 2");
        send(mc, "create Atlas", "Atlas registered and queued");
        steps.add(new Step("Atlas online", () -> mc.level.players().size() == 2));
        send(mc, "create stop", "stop registered and queued");
        steps.add(new Step("stop online", () -> mc.level.players().size() == 3));

        tab(mc, "", FULL);
        tab(mc, "ta", "talk");
        tab(mc, "cr");
        tab(mc, "help ", FULL);
        tab(mc, "skin ", "list", "set", "status", "reset");
        tab(mc, "talk ", "Atlas", "stop", "all");
        tab(mc, "follow s", "stop");
        tab(mc, "follow Atlas,s", "stop");
        tab(mc, "follow Atlas, ");
        tab(mc, "talk Atlas ");
        tab(mc, "mine Atlas ", "iron");
        tab(mc, "skin set ", "Atlas", "stop");
        tab(mc, "confirm ", "Atlas", "stop");
        tab(mc, "limit ", host);
        server("live permissions", this::permissions);
        send(mc, "follow stop", "stop is online and running follow");
        send(mc, "status Atlas", "Idle");
        server("capture follow", () -> followTicket = activeFollow());
        send(mc, "Atlas follow", "Tab for more");
        send(mc, "tlak Atlas hello", "Tab for more");
        send(mc, "follow", "Use /minebot follow");
        send(mc, "talk Atlas", "Use /minebot talk");
        send(mc, "talk Atlas 你好， stop 还在跟随吗？", "AI unavailable");
        send(mc, "wait stop, Atlas", "Use /minebot wait");
        send(mc, "wait stop,Missing", "Unknown or unavailable companion");
        send(mc, "wait @a", "Use /minebot wait");
        send(mc, "limit Atlas 0", "unambiguous player name");
        send(mc, "status stop", "Following");
        send(mc, "status Atlas", "Idle");
        server("invalid orders", () -> check(activeFollow() == followTicket, "follow task replaced"));

        send(mc, "rename Atlas " + host, "Companion name set to " + host);
        tab(mc, "status ", host, "stop", "all");
        tab(mc, "limit ", host);
        send(mc, "limit " + host + " 4", "Registered 2 / 4");
        send(mc, "limit", "Registered 2 / 4");
        tab(mc, "cr", "create");
        send(mc, "status " + host, host + " is online");
        send(mc, "resetname " + host, "Companion name set to Atlas");
        send(mc, "status Atlas", "Idle");
        send(mc, "stop Atlas,stop", "stop is online and stopped");
        send(mc, "leave stop", "leave requested");
        steps.add(new Step("stop offline", () -> mc.level.players().size() == 2));
        tab(mc, "talk ", "Atlas", "all");
        tab(mc, "status ", "Atlas", "stop", "all");
    }

    private void send(Minecraft mc, String tail, String expected) {
        steps.add(new Step("command " + tail.split(" ")[0] + " #" + steps.size(), () -> {
            if (!sent) {
                replies = "";
                sent = true;
                mc.getConnection().sendCommand("minebot " + tail);
            }
            return replies.contains(expected);
        }));
    }

    private static StringReader reader(String command) {
        var reader = new StringReader(command);
        reader.skip(); // Match vanilla's leading slash and cursor offsets.
        return reader;
    }

    private void tab(Minecraft mc, String tail, String... values) {
        String input = "/minebot " + tail;
        String prefix = input.substring(0, 1 + Math.max(input.lastIndexOf(' '), input.lastIndexOf(',')));
        steps.add(new Step("Tab " + tail.split(" ")[0] + " #" + steps.size(), () -> {
            // Only one outstanding request: the vanilla provider cancels older completions.
            if (pending == null) pending = CommandProbeApi.client(mc.getConnection(), reader(input))
                    .thenAccept(result -> {
                        var expected = new HashSet<String>();
                        for (String value : values) expected.add(prefix + value);
                        for (var item : result.getList())
                            check(expected.remove(item.apply(input)), "unexpected completion or replacement range");
                        check(expected.isEmpty(), "missing " + expected.size() + " completions");
                    });
            return completed();
        }));
    }

    private void server(String label, Runnable action) {
        steps.add(new Step(label, () -> {
            if (pending == null) pending = CompletableFuture.runAsync(action, target);
            return completed();
        }));
    }

    private boolean completed() {
        if (!pending.isDone()) return false;
        pending.join();
        return true;
    }

    private ServerPlayer host() {
        var player = target.getPlayerList().getPlayer(owner);
        check(target.isSameThread() && target.isSingleplayer() && !target.isPublished()
                && target.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize().equals(world)
                && !target.getWorldData().isAllowCommands() && player != null && player.gameMode() == GameType.SURVIVAL
                && target.isSingleplayerOwner(player.nameAndId()) && !target.getPlayerList().isOp(player.nameAndId()),
                "original survival host without cheats required");
        return player;
    }

    private void permissions() {
        var host = host();
        var actors = target.getPlayerList().getPlayers();
        check(actors.size() == 3, "expected two companions");
        for (var actor : actors) {
            for (String op : List.of("", "limit ", "talk ")) {
                var result = CommandProbeApi.server(actor, reader("/minebot " + op)).getNow(null);
                check(result != null, "incomplete server suggestions");
                var expected = actor != host ? Set.of() : switch (op) {
                    case "" -> Set.of(FULL);
                    case "limit " -> Set.of(host.nameAndId().name());
                    default -> Set.of("Atlas", "stop", "all");
                };
                var actual = new HashSet<String>();
                for (var item : result.getList()) actual.add(item.getText());
                check(actual.equals(expected), "wrong server scope for " + op);
            }
        }
    }

    /** Probe JAR has no mod compile dependency. Inspect public counters and ticket identity on the server only. */
    private Object activeFollow() {
        try {
            var manager = ((Optional<?>) Class.forName("dev.minebot.MineBot")
                    .getMethod("sessions", MinecraftServer.class).invoke(null, target)).orElseThrow();
            var stats = manager.getClass().getMethod("stats").invoke(manager);
            var snapshot = stats.getClass().getMethod("snapshot").invoke(stats);
            for (String field : List.of("requests", "transports")) {
                var counts = snapshot.getClass().getMethod(field).invoke(snapshot);
                check((long) counts.getClass().getMethod("attempts").invoke(counts) == 0, "unexpected " + field);
            }
            var registry = manager.getClass().getMethod("registry").invoke(manager);
            var ids = (List<?>) registry.getClass().getMethod("resolve", UUID.class, String.class)
                    .invoke(registry, owner, "stop");
            var id = ids.getFirst();
            var slot = ((Optional<?>) manager.getClass().getMethod("task", id.getClass())
                    .invoke(manager, id)).orElseThrow();
            return ((Optional<?>) slot.getClass().getMethod("active").invoke(slot)).orElseThrow();
        } catch (ReflectiveOperationException failure) {
            throw new ProbeFailure("task and metrics inspection failed");
        }
    }
}
