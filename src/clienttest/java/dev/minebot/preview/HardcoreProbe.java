package dev.minebot.preview;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.List;
import java.util.UUID;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.level.storage.LevelResource;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** T04. Create one disposable hardcore save, then reopen it in a new integrated server. */
public final class HardcoreProbe implements ClientModInitializer {
    private static final UUID HOST = UUID.fromString("00000000-0000-4000-8000-000000000971");
    private static final String NAME = "MineBotHardcore";
    private static final String LOCK = "dead (hardcore mode, revival disabled)";
    private static final int DIAMONDS = 7;
    private enum Step { TITLE, LOAD, CREATE, VERIFY, SAVE }
    private record Frame(MinecraftServer server, int tick, boolean removed, int diamonds) {}
    private record Request(String command, String expected) {}

    private final ArrayDeque<Request> requests = new ArrayDeque<>();
    private volatile Step step = Step.TITLE;
    private volatile Frame frame;
    private volatile String fault;
    private volatile UUID body;
    private ServerPlayer dying;
    private Path root, world;
    private MinecraftServer previous;
    private String receipt, replies = "";
    private long started;
    private int since;
    private boolean ended;

    @Override
    public void onInitializeClient() {
        if (!"hardcore".equals(System.getProperty("minebot.probe"))) return;
        root = FabricLoader.getInstance().getGameDir().toAbsolutePath().normalize();
        if (!marked()) return;
        started = System.nanoTime();
        ClientReceiveMessageEvents.GAME.register((message, overlay) -> {
            if (!overlay) replies += "\n" + message.getString();
        });
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
            if (!handler.player.getUUID().equals(HOST) && (step != Step.CREATE || body != null))
                fault = "unexpected login " + handler.player.getUUID();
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

    private void open(Minecraft mc) throws Exception {
        var saves = mc.getLevelSource().getBaseDir().toAbsolutePath().normalize();
        check(marked() && mc.gameDirectory.toPath().toAbsolutePath().normalize().equals(root)
                && mc.level == null && !mc.hasSingleplayerServer() && saves.equals(root.resolve("saves"))
                && saves.toRealPath().equals(root.toRealPath().resolve("saves")), "unexpected instance");
        world = saves.resolve(NAME);
        try (var paths = Files.list(saves)) {
            check(paths.toList().equals(previous == null ? List.of() : List.of(world)), "isolated saves required");
        }
        mc.options.pauseOnLostFocus = false;
        advance(Step.LOAD);
        var flow = mc.createWorldOpenFlows();
        if (previous == null) {
            check(Files.notExists(world, NOFOLLOW_LINKS), "fresh world required");
            flow.createFreshLevel(NAME, ProbeWorld.settings(NAME, false, true), new WorldOptions(2604004L, false, false),
                    registries -> registries.lookupOrThrow(Registries.WORLD_PRESET)
                            .getOrThrow(WorldPresets.FLAT).value().createWorldDimensions(), new TitleScreen());
        } else {
            check(world.toRealPath().equals(saves.toRealPath().resolve(NAME))
                    && Files.isRegularFile(world.resolve("level.dat"), NOFOLLOW_LINKS), "missing hardcore save");
            try (var paths = Files.walk(world)) {
                check(paths.allMatch(p -> Files.isDirectory(p, NOFOLLOW_LINKS) || Files.isRegularFile(p, NOFOLLOW_LINKS)),
                        "unexpected link in save");
            }
            check(saved(previous), "missing death record on disk");
            flow.openWorld(NAME, () -> fault = "reopen cancelled");
        }
    }

    private void advance(Step next) {
        started = System.nanoTime();
        since = frame == null ? 0 : frame.tick;
        replies = "";
        step = next;
    }

    private void checks(String name) {
        requests.add(new Request("minebot bot status " + name, name + " is " + LOCK));
        requests.add(new Request("minebot bot join " + name, LOCK));
        requests.add(new Request("ai " + name + " {join}", LOCK));
    }

    private void verify(Minecraft mc) {
        if (previous == null) {
            checks("Atlas");
            requests.add(new Request("minebot bot rename Atlas Orion", "Companion name set to Orion."));
        }
        checks("Orion");
        requests.add(new Request("minebot bot join all", "No available registrations"));
        requests.add(new Request("minebot bot create Nova", "No slots left"));
        requests.add(new Request("minebot bot status all", "Online 0 · Registered 1 / 1 · Frozen 0 · Available 0"));
        send(mc, Step.VERIFY, requests.element().command);
    }

    private void send(Minecraft mc, Step next, String command) {
        advance(next);
        System.out.println("HARDCORE_PROBE " + (previous == null ? "fresh" : "reload") + " /" + command);
        mc.getConnection().sendCommand(command);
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
            if (f == null || mc.player == null || mc.player.tickCount < 20 || mc.getConnection() == null
                    || ProbeApi.screen(mc) != null) return;
            check(marked() && mc.getSingleplayerServer() == f.server && f.server != previous && !f.server.isPublished()
                    && mc.getConnection().getConnection().isMemoryConnection() && mc.player.getUUID().equals(HOST),
                    "unexpected connection");
            int age = f.tick - since;
            switch (step) {
                case LOAD -> {
                    if (previous == null) send(mc, Step.CREATE, "minebot bot create Atlas");
                    else if (age >= 60 && f.removed && f.diamonds == DIAMONDS && saved(f.server)) verify(mc);
                }
                case CREATE -> {
                    if (f.removed && f.diamonds == DIAMONDS && age >= 60 && saved(f.server)) verify(mc);
                }
                case VERIFY -> {
                    check(f.removed && f.diamonds == DIAMONDS, "body returned or item total changed " + f);
                    if (age < 6 || !replies.contains(requests.element().expected)) return;
                    requests.remove();
                    if (!requests.isEmpty()) send(mc, Step.VERIFY, requests.element().command);
                    else finish(mc, f);
                }
                default -> throw new IllegalStateException("unexpected step");
            }
        } catch (Exception failure) {
            ended = true;
            System.out.println("HARDCORE_PROBE_FAIL hardcore " + step + " " + requests.peek() + " " + failure);
            if (frame != null && mc.getSingleplayerServer() == frame.server && mc.level != null)
                mc.disconnectFromWorld(ClientLevel.DEFAULT_QUIT_MESSAGE);
            mc.stop();
        }
    }

    private void finish(Minecraft mc, Frame f) throws Exception {
        advance(Step.SAVE);
        mc.disconnectFromWorld(ClientLevel.DEFAULT_QUIT_MESSAGE);
        check(fault == null && saved(f.server), "save failed " + fault);
        frame = null;
        if (previous == null) {
            previous = f.server;
            advance(Step.TITLE);
        } else {
            ended = true;
            System.out.println("HARDCORE_PROBE_PASS hardcore body=" + body + " reload=true registered=1/1 diamonds=" + f.diamonds);
            mc.stop();
        }
    }

    private boolean saved(MinecraftServer server) throws Exception {
        var marker = world.resolve("minebot").resolve(body + ".state");
        if (!Files.isRegularFile(marker, NOFOLLOW_LINKS)) return false;
        String state = Files.readString(marker);
        if (!state.endsWith(" HARDCORE")) return false;
        check(state.contains(" " + body + " " + HOST + " ") && state.contains(" DEAD ") && state.contains(" v2 ")
                && (receipt == null || receipt.equals(state)), "changed death record");
        receipt = state;
        var file = server.getWorldPath(LevelResource.PLAYER_DATA_DIR).resolve(body + ".dat");
        check(Files.isRegularFile(file, NOFOLLOW_LINKS), "missing saved body");
        var tag = NbtIo.readCompressed(file, NbtAccounter.create(16L << 20));
        check(tag.getBooleanOr("minebot:hardcore", false) && !tag.getBooleanOr("minebot:keep_inventory", true)
                && tag.getList("Inventory").orElseThrow().isEmpty(), "saved death flags or inventory mismatch");
        return true;
    }

    private void server(MinecraftServer server) {
        Step current = step;
        if (current == Step.TITLE || current == Step.SAVE || fault != null) return;
        try {
            var level = server.overworld();
            check(marked() && server.isSingleplayer() && !server.isPublished() && level.isFlat() && server.isHardcore()
                    && server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize().equals(world)
                    && !server.getWorldData().isAllowCommands() && !ProbeApi.rules(server).get(GameRules.KEEP_INVENTORY)
                    && server.getSingleplayerProfile().id().equals(HOST)
                    && server.getSingleplayerProfile().name().equals("ProbeHost"), "unexpected world or host");
            var players = server.getPlayerList();
            var host = players.getPlayer(HOST);
            if (host == null) return;
            check(host.isAlive() && host.level() == level && host.gameMode() == GameType.SURVIVAL
                    && !players.isOp(host.nameAndId()), "unexpected host state");
            for (var player : players.getPlayers()) {
                if (player == host) continue;
                // Carpet schedules the original player's removal after its death callback.
                if (player == dying && current == Step.CREATE) return;
                check(current == Step.CREATE && body == null && player.level() == level && player.isAlive()
                        && player.gameMode() == GameType.SURVIVAL && !players.isOp(player.nameAndId())
                        && player.getUUID().version() == 8, "unexpected body " + player.getUUID());
                if (player.tickCount < 10 || !player.connection.hasClientLoaded()) return;
                body = player.getUUID();
                dying = player;
                check(player.getInventory().isEmpty() && diamonds(host) == 0, "unexpected initial inventory");
                player.getInventory().setItem(3, new ItemStack(Items.DIAMOND, DIAMONDS));
                check(player.hurtServer(level, level.damageSources().genericKill(), Float.MAX_VALUE), "kill rejected");
                check(diamonds(host) == DIAMONDS, "wrong death drops");
                System.out.println("HARDCORE_PROBE hardcore=true death=" + body + " diamonds=" + DIAMONDS);
                return;
            }
            boolean removed = body != null && players.getPlayer(body) == null && level.getEntityInAnyDimension(body) == null;
            if (removed) dying = null;
            int total = diamonds(host);
            check(total <= DIAMONDS, "duplicated diamonds " + total);
            frame = new Frame(server, server.getTickCount(), removed, total);
        } catch (Exception failure) {
            fault = "server " + failure;
        }
    }

    private static int diamonds(ServerPlayer host) {
        int total = host.getInventory().countItem(Items.DIAMOND);
        for (var item : host.level().getEntitiesOfClass(ItemEntity.class, host.getBoundingBox().inflate(64)))
            if (item.getItem().is(Items.DIAMOND)) total += item.getItem().getCount();
        return total;
    }
}
