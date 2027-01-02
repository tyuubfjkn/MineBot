package dev.minebot.preview;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.context.CommandContextBuilder;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.EntityAttachment;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.level.storage.LevelData;
import net.minecraft.world.level.storage.LevelResource;

/** Opt-in chat completion and command packet checks on a private, disposable survival connection. */
public final class CommandProbe implements ClientModInitializer {
    private static final String NAME = "MineBotTab";
    private static final String[] GROUPS = {"help", "bot", "config", "admin", "talk", "command", "context"};
    private static final String[] FULL = {"help", "bot", "config", "admin", "talk", "command", "context", "stop"};
    private static final String[] CONTEXT = {"status", "show", "compact", "clear", "limit", "transfer", "confirm"};
    private static final String[] ACTIONS = {"follow", "wait", "return", "retreat", "mine", "deliver",
            "bridge", "confirm", "resume", "stop"};
    private static final String[] FULL_BOT = {"create", "join", "leave", "status", "rename", "resetname", "skin"};
    private record Inspection(Object manager, long commands) {}
    private record Step(String label, BooleanSupplier done) {}
    private final ArrayDeque<Step> steps = new ArrayDeque<>();
    private Path root, world;
    private MinecraftServer target;
    private UUID owner;
    private CompletableFuture<?> pending;
    private String replies = "";
    private long started;
    private boolean sent, ended;
    private InputProbe chat;
    private int tabTicks;
    private boolean setup;

    private static final class InputProbe extends ChatScreen {
        InputProbe() { super("", false); }
        void type(String command) { input.setValue(command); }
        String value() { return input.getValue(); }
    }
    private static final String CANARY = "MBSyntheticProbeOnly";
    private boolean echoedCanary;
    private int migrationHints = -1; // Client thread only.
    private long commandsBefore; // Server thread only.
    private Object followTicket; // Server thread only.

    private static final Pattern INTERNAL = Pattern.compile("MB-[0-9a-f]{13}");
    private record Body(UUID uuid, String profile, AbstractClientPlayer entity) {}
    private Body atlas, stop;
    private String ownerName;
    private final List<String> system = new ArrayList<>();
    private boolean rawName;
    private int stable;
    private String mismatch = "";

    @Override
    public void onInitializeClient() {
        setup = "setup".equals(System.getProperty("minebot.probe"));
        if (!setup && !"tab".equals(System.getProperty("minebot.probe"))) return;
        root = FabricLoader.getInstance().getGameDir().toAbsolutePath().normalize();
        if (!marked()) return;
        started = System.nanoTime();
        ClientReceiveMessageEvents.GAME.register((message, overlay) -> {
            if (target == null) return;
            String text = message.getString();
            if (text.contains(CANARY)) echoedCanary = true;
            rawName |= INTERNAL.matcher(text).find();
            if (overlay) return;
            system.add(text);
            if (sent) replies += "\n" + text;
            if (migrationHints >= 0 && text.contains("/minebot bot status")) migrationHints++;
        });
        ClientTickEvents.END_CLIENT_TICK.register(this::tick);
    }

    private boolean marked() {
        return Files.isRegularFile(root.resolve(".minebot-probe"), LinkOption.NOFOLLOW_LINKS);
    }

    private static final class ProbeFailure extends RuntimeException {
        ProbeFailure(String reason) { super(reason); }
    }

    static void check(boolean ok, String reason) {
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
        if (!setup) mc.options.pauseOnLostFocus = false;
        mc.createWorldOpenFlows().createFreshLevel(NAME, ProbeApi.settings(NAME, false),
                new WorldOptions(2604001L, false, false), registries -> registries.lookupOrThrow(Registries.WORLD_PRESET)
                        .getOrThrow(WorldPresets.FLAT).value().createWorldDimensions(), new TitleScreen());
    }

    private void tick(Minecraft mc) {
        if (ended) return;
        String result = setup ? "SETUP_PROBE_PASS setup" : "TAB_PROBE_PASS tab";
        try {
            check(!echoedCanary, "setup input echoed in game feedback");
            check(!rawName, "internal account in game feedback");
            check(System.nanoTime() - started < (target == null ? 180L : 20L) * 1_000_000_000, "timeout " + mismatch);
            if (world == null) {
                if (ProbeApi.screen(mc) instanceof TitleScreen && !ProbeApi.hasOverlay(mc) && mc.isGameLoadFinished())
                    create(mc);
                return;
            }
            var screen = ProbeApi.screen(mc);
            if (mc.player == null || mc.player.tickCount < 15
                    || screen != chat && !(setup && SetupProbe.isForm(screen))) return;
            var server = mc.getSingleplayerServer();
            check(marked() && server != null && !server.isPublished() && mc.getConnection() != null
                    && mc.getConnection().getConnection().isMemoryConnection()
                    && (target == null || target == server), "unexpected connection");
            if (target == null) {
                check(world.toRealPath().equals(root.toRealPath().resolve("saves").resolve(NAME)), "unexpected path");
                target = server;
                owner = mc.player.getUUID();
                if (setup) setupSuite(mc);
                else suite(mc, mc.player.getGameProfile().name());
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
            result = (setup ? "SETUP_PROBE_FAIL setup " : "TAB_PROBE_FAIL tab ")
                    + (steps.isEmpty() ? "startup" : steps.getFirst().label)
                    + " " + (cause instanceof ProbeFailure ? cause.getMessage() : cause.getClass().getSimpleName());
        }
        ended = true;
        if (target != null && mc.getSingleplayerServer() == target && mc.level != null)
            mc.disconnectFromWorld(ClientLevel.DEFAULT_QUIT_MESSAGE);
        System.out.println(result);
        mc.stop();
    }

    private void setupSuite(Minecraft mc) {
        server("host", () -> check(host().nameAndId().name().equals("ProbeHost"), "isolated host required"));
        form(mc, "first setup", screen -> SetupProbe.first(screen, CANARY), true);
        send(mc, "config model interval 17", "Interval 17s");
        form(mc, "change address and cancel", screen -> SetupProbe.cancel(screen, CANARY), false);
        form(mc, "change only model", SetupProbe::change, true);
        send(mc, "config model status", "Enabled", "Used 0 / 5", "Interval 17s");
        server("reject invalid replacement", () -> SetupProbe.reject(host()));
        receipt("Previous model still enabled.");
        send(mc, "config model status", "Enabled", "Used 0 / 5", "Interval 17s");
        form(mc, "restore previous model", SetupProbe::restore, true);
        form(mc, "verify restored model", SetupProbe::verifyRestored, false);
        send(mc, "config model off", "Model off.");
        form(mc, "verify cleared secrets", SetupProbe::verifyOff, false);
        server("no requests", this::inspect);
    }

    private void form(Minecraft mc, String label, Consumer<Screen> action, boolean enables) {
        send(mc, "config model setup");
        steps.add(new Step(label, () -> {
            var screen = ProbeApi.screen(mc);
            if (!SetupProbe.isForm(screen)) return false;
            system.clear();
            action.accept(screen);
            check(ProbeApi.screen(mc) == null, "setup did not close");
            return true;
        }));
        if (enables) receipt("Model enabled for this session. 5 requests left.");
    }

    private void receipt(String text) {
        steps.add(new Step(text, () -> system.stream().anyMatch(line -> line.contains(text))));
    }

    private void suite(Minecraft mc, String host) {
        ownerName = host;
        server("host", () -> host());
        tab(mc, "", FULL);
        tab(mc, "ta", "talk");
        tab(mc, "cr");
        tab(mc, "help ", GROUPS);
        tab(mc, "bot ", FULL_BOT);
        tab(mc, "bot cr", "create");
        tab(mc, "config ", "model", "work");
        tab(mc, "admin ", "limit");
        tab(mc, "command ", ACTIONS);
        tab(mc, "talk ");
        tab(mc, "context ", CONTEXT);
        tab(mc, "context limit ");
        tab(mc, "bot join ", "MineBot");
        tab(mc, "config model ", "setup", "status", "test", "interval", "limit", "off");
        tab(mc, "config work ", "preview", "confirm", "status", "off");
        tab(mc, "bot skin ", "list", "set", "status", "reset");
        tab(mc, "admin limit ", host);
        tab(mc, "admin limit " + host + " ", "reset");
        send(mc, "bot status", "Registered 0 / 1");
        send(mc, "admin limit", "Registered 0 / 1");
        server("empty queries", () -> check(target.getPlayerList().getPlayers().size() == 1
                && Files.notExists(world.resolve("minebot/local.json")), "query registered a companion"));
        send(mc, "admin limit " + host + " 2", "Registered 0 / 2");
        send(mc, "bot create Atlas", "Atlas registered and queued");
        steps.add(new Step("Atlas online", () -> mc.level.players().size() == 2));
        bind(mc, true);
        names(mc, "Atlas", null);
        event("multiplayer.player.joined", "Atlas");
        send(mc, "bot create stop", "stop registered and queued");
        steps.add(new Step("stop online", () -> mc.level.players().size() == 3));
        bind(mc, false);
        names(mc, "Atlas", "stop");
        event("multiplayer.player.joined", "stop");

        tab(mc, "", FULL);
        tab(mc, "ta", "talk");
        tab(mc, "cr");
        tab(mc, "fo");
        tab(mc, "st", "stop");
        tab(mc, "help ", GROUPS);
        tab(mc, "command ", ACTIONS);
        tab(mc, "bot ", FULL_BOT);
        tab(mc, "bot cr", "create");
        tab(mc, "config ", "model", "work");
        tab(mc, "admin ", "limit");
        tab(mc, "bot skin ", "list", "set", "status", "reset");
        tab(mc, "talk ", "Atlas", "stop", "all");
        tab(mc, "command follow s", "stop");
        tab(mc, "command follow Atlas,s", "stop");
        tab(mc, "command follow Atlas, ");
        tab(mc, "talk Atlas ");
        tab(mc, "command mine Atlas ", "iron");
        tab(mc, "bot skin set ", "Atlas", "stop");
        tab(mc, "command confirm ", "Atlas", "stop");
        tab(mc, "admin limit ", host);
        tab(mc, " command  fo", "follow");
        tab(mc, " bot  status  A", "Atlas", "all");
        server("live permissions", this::permissions);
        exerciseChat(mc);
        contextSuite(mc);
        send(mc, "help command", "follow");
        server("command count before grouped and legacy inputs", () -> commandsBefore = inspect().commands());
        // Each leaf is valid in another group. A disabled model alone cannot prove that /ai skipped talk.
        send(mc, "bot follow Atlas", "/minebot ");
        send(mc, "command status Atlas", "/minebot ");
        packet(mc, "legacy root absent", "ai Atlas {Is this place safe?}", "");
        send(mc, "help", "/minebot stop all", "/minebot command follow", "/minebot admin limit");
        packet(mc, "inline setup token", "minebot config model setup token=" + CANARY, "/minebot config model setup");
        server("rejected packets never entered routing", () -> check(inspect().commands() == commandsBefore,
                "unexpected route for wrong group, /ai or inline setup"));

        // A parsed legacy query fails during lookup. The grouped follow reply fences off its feedback.
        steps.add(new Step("start counting migration hints", () -> {
            migrationHints = 0;
            return true;
        }));
        send(mc, "status Missing", "Unknown or unavailable companion");
        send(mc, "command follow stop", "stop is online and running follow");
        steps.add(new Step("failed alias kept the hint available", () -> {
            check(migrationHints == 0, "migration hint before first successful alias");
            return true;
        }));
        send(mc, "status Atlas", "Atlas is online", "Idle", "/minebot bot status");
        send(mc, "status Atlas", "Atlas is online", "Idle");
        // A distinct reply on the same connection follows any feedback from both aliases.
        send(mc, "bot status stop", "stop is online", "Following");
        steps.add(new Step("single migration hint", () -> {
            check(migrationHints == 1, "expected one migration hint, got " + migrationHints);
            migrationHints = -1;
            return true;
        }));
        // RunStats counts the failed lookup as well as the four successful routes.
        server("one execution per grouped and flat input", () -> check(inspect().commands() == commandsBefore + 5,
                "wrong routed command count"));
        server("capture follow", () -> followTicket = activeFollow());
        send(mc, "Atlas follow", "/minebot ");
        send(mc, "tlak Atlas hello", "/minebot ");
        send(mc, "command follow", "/minebot command follow");
        send(mc, "talk Atlas", "/minebot talk");
        send(mc, "talk Atlas 你好， stop 还在跟随吗？", "AI unavailable");
        send(mc, "command wait stop, Atlas", "/minebot command wait");
        send(mc, "command wait stop,Missing", "Unknown or unavailable companion");
        send(mc, "command wait @a", "/minebot command wait");
        send(mc, "admin limit Atlas 0", "unambiguous player name");
        send(mc, "bot status stop", "Following");
        send(mc, "bot status Atlas", "Idle");
        server("invalid orders", () -> check(activeFollow() == followTicket, "follow task replaced"));

        send(mc, "bot rename Atlas " + host, "Companion name set to " + host);
        names(mc, host, "stop");
        // A renamed companion's registered name remains reserved.
        send(mc, "bot rename stop Atlas", "Unknown or unavailable companion");
        names(mc, host, "stop");
        tab(mc, "bot status ", host, "stop", "all");
        tab(mc, "admin limit ", host);
        send(mc, "admin limit " + host + " 4", "Registered 2 / 4");
        send(mc, "bot status", "Registered 2 / 4");
        tab(mc, "cr");
        tab(mc, "bot cr", "create");
        send(mc, "bot status " + host, host + " is online");
        send(mc, "bot resetname " + host, "Companion name set to Atlas");
        names(mc, "Atlas", "stop");
        send(mc, "bot status Atlas", "Idle");
        send(mc, "command stop Atlas,stop", "Atlas is online and stopped", "stop is online and stopped");
        send(mc, "command follow stop", "stop is online and running follow");
        send(mc, "stop all", "Atlas is online and stopped", "stop is online and stopped");

        send(mc, "bot rename stop Nova", "Companion name set to Nova");
        names(mc, "Atlas", "Nova");
        send(mc, "bot rename Atlas nOvA", "Unknown or unavailable companion");
        tab(mc, "bot status ", "Atlas", "Nova", "all");
        send(mc, "bot status stop", "Unknown or unavailable companion");
        send(mc, "bot status Nova", "Nova is online");
        names(mc, "Atlas", "Nova");

        steps.add(new Step("begin death messages", () -> {
            system.clear();
            return true;
        }));
        server("kill second by UUID", () -> {
            var hostPlayer = host();
            var bot = target.getPlayerList().getPlayer(stop.uuid);
            check(bot != null && bot != hostPlayer && bot.getGameProfile().name().equals(stop.profile),
                    "second identity");
            // Keep the new body in sight of the stationary owner in the private flat world.
            var level = hostPlayer.level();
            var point = hostPlayer.blockPosition().north(6);
            hostPlayer.setRespawnPosition(new ServerPlayer.RespawnConfig(
                    LevelData.RespawnData.of(level.dimension(), point, 0, 0), true), false);
            check(bot.hurtServer(level, level.damageSources().genericKill(), Float.MAX_VALUE), "kill rejected");
        });
        event("death.attack.genericKill", "Nova");
        event("multiplayer.player.left", "Nova");
        event("multiplayer.player.joined", "Nova");
        steps.add(new Step("respawn notice", () -> system.stream()
                .anyMatch(text -> text.startsWith("Nova · respawned "))));
        bind(mc, false);
        names(mc, "Atlas", "Nova");
        send(mc, "bot resetname Nova", "Companion name set to stop");
        names(mc, "Atlas", "stop");
        send(mc, "bot leave stop", "leave requested");
        steps.add(new Step("stop offline", () -> mc.level.players().size() == 2));
        event("multiplayer.player.left", "stop");
        names(mc, "Atlas", null);
        tab(mc, "talk ", "Atlas", "all");
        tab(mc, "bot status ", "Atlas", "stop", "all");
        tab(mc, "context status ", "Atlas", "all");
        send(mc, "context limit Atlas,stop 8192", "Companion is offline");
        send(mc, "admin limit " + host + " 1", "Registered 2 / 1", "Frozen 1");
        send(mc, "context limit Atlas,stop 8192", "Companion frozen");
        send(mc, "context status Atlas", "Context ", "65536");
        send(mc, "admin limit " + host + " 4", "Registered 2 / 4");

        // The first UUID now reuses the second UUID's released alias.
        send(mc, "bot rename Atlas Nova", "Companion name set to Nova");
        names(mc, "Nova", null);
        tab(mc, "talk ", "Nova", "all");
        tab(mc, "context show ", "Nova", "all");
        send(mc, "context status Atlas", "Unknown or unavailable companion");
        send(mc, "bot leave Nova", "Nova is leaving");
        event("multiplayer.player.left", "Nova");
        names(mc, null, null);
        send(mc, "bot join Nova", "Nova is joining");
        event("multiplayer.player.joined", "Nova");
        bind(mc, true);
        names(mc, "Nova", null);
        send(mc, "bot status Nova", "Nova is online");
        server("free command metrics", this::inspect);
    }

    private void contextSuite(Minecraft mc) {
        tab(mc, "context ", CONTEXT);
        for (var setting : CONTEXT) tab(mc, "context " + setting + " ", "Atlas", "stop", "all");
        tab(mc, "context limit Atlas,s", "stop");
        tab(mc, "context limit Atlas ");
        send(mc, "help context", "/minebot context show", "/minebot context limit <target> <8192..65536>");
        send(mc, "context status Atlas", "Context ", "65536");
        send(mc, "context limit Atlas 8192", "Context limit", "8192");
        send(mc, "context limit Atlas 8191", "/minebot context limit");
        send(mc, "context limit Atlas 65537", "/minebot context limit");
        send(mc, "context limit Atlas,Missing 65536", "Unknown or unavailable companion");
        send(mc, "context status Atlas", "Context ", "8192");
        send(mc, "context status Atlas,stop", "Context ", "65536");
        send(mc, "context limit stop,Atlas 32768", "Context limit", "32768");
        send(mc, "context status all", "Context ", "32768");
        send(mc, "context show Atlas", "Context summary");
        send(mc, "context compact Atlas", "Context compacted");
        send(mc, "context clear Atlas", "Context cleared");
        send(mc, "context limit Atlas 65536", "Context limit", "65536");
        server("context controls used no model", this::inspect);
    }

    // Bind by admission order, never by the displayed name under test.
    private void bind(Minecraft mc, boolean first) {
        steps.add(new Step(first ? "identify first" : "identify second", () -> {
            Body previous = first ? atlas : stop;
            var others = mc.level.players().stream().filter(p -> !p.getUUID().equals(owner)
                    && (first || !p.getUUID().equals(atlas.uuid))).toList();
            if (others.size() != 1) return false;
            var player = others.getFirst();
            var body = new Body(player.getUUID(), player.getGameProfile().name(), player);
            check(INTERNAL.matcher(body.profile).matches(), "changed account");
            if (previous != null) {
                if (previous.entity == player) return false;
                check(previous.uuid.equals(body.uuid) && previous.profile.equals(body.profile), "rejoin identity");
            }
            if (first) atlas = body;
            else stop = body;
            return true;
        }));
    }

    private void event(String key, String alias) {
        String expected = Component.translatable(key, Component.literal(alias)).getString();
        steps.add(new Step(key + " " + alias, () -> system.contains(expected)));
    }

    private void names(Minecraft mc, String first, String second) {
        steps.add(new Step("names " + first + "/" + second, () -> {
            mismatch = inspect(mc, first, second);
            if (!mismatch.isEmpty()) stable = 0;
            else if (++stable >= 3) {
                stable = 0;
                System.out.println("TAB_NAMES_PASS " + first + "/" + second);
                return true;
            }
            return false;
        }));
        // The legacy client fallback must never change the server scoreboard.
        server("real teams", () -> {
            host();
            for (var player : target.getPlayerList().getPlayers())
                check(player.getTeam() == null, "server team mutated");
        });
    }

    private String inspect(Minecraft mc, String first, String second) {
        var labels = new ArrayList<Display.TextDisplay>();
        for (var e : mc.level.entitiesForRendering()) if (e instanceof Display.TextDisplay d) labels.add(d);
        int expected = (first == null ? 0 : 1) + (second == null ? 0 : 1);
        if (labels.size() != expected) return "missing or stale display";
        if (mc.level.players().size() != expected + 1
                || mc.getConnection().getListedOnlinePlayers().size() != expected + 1) return "roster";
        if (!mc.player.getUUID().equals(owner) || !mc.player.getGameProfile().name().equals(ownerName)
                || !ProbeApi.nativeTag(mc.player, false)
                || !tabName(mc, mc.player, ownerName)) return "host changed";
        String issue = inspectBody(mc, atlas, first, labels);
        if (!issue.isEmpty()) return "first " + issue;
        issue = inspectBody(mc, stop, second, labels);
        return issue.isEmpty() ? "" : "second " + issue;
    }

    private static boolean tabName(Minecraft mc, AbstractClientPlayer player, String alias) {
        var info = mc.getConnection().getPlayerInfo(player.getUUID());
        return info != null && info.getProfile().id().equals(player.getUUID())
                && info.getProfile().name().equals(player.getGameProfile().name())
                && mc.getConnection().getListedOnlinePlayers().contains(info)
                && alias.equals(ProbeApi.tabName(mc, info));
    }

    private static String inspectBody(Minecraft mc, Body body, String alias, List<Display.TextDisplay> labels) {
        if (body == null) return alias == null ? "" : "missing binding";
        if (alias == null) {
            return mc.getConnection().getPlayerInfo(body.uuid) == null
                    && mc.level.getScoreboard().getPlayersTeam(body.profile) == null
                    && mc.level.players().stream().noneMatch(p -> p.getUUID().equals(body.uuid)) ? "" : "stale player";
        }
        var p = body.entity;
        if (mc.level.players().stream().noneMatch(found -> found == p) || p.isRemoved() || !p.getUUID().equals(body.uuid)
                || !p.getGameProfile().name().equals(body.profile)) return "body replaced";
        if (!tabName(mc, p, alias)) return "Tab";
        if (!ProbeApi.nativeTag(p, true)) return "native tag";
        var attachment = p.getAttachments().getNullable(EntityAttachment.NAME_TAG, 0, p.getYRot());
        if (attachment == null) return "missing head anchor";
        var anchor = p.position().add(attachment).add(0, 0.6, 0);
        var atHead = labels.stream().filter(label -> label.position().distanceTo(anchor) < 0.24).toList();
        if (atHead.size() != 1) return "misplaced or duplicate";
        var label = atHead.getFirst();
        labels.remove(label); // One display can never satisfy two different players.
        var state = label.textRenderState();
        if (state == null) return "label metadata";
        String text = state.text().getString();
        String[] lines = text.split("\n", -1);
        return lines.length == 3 && lines[0].equals(alias) && lines[1].startsWith("HP ")
                && lines[1].contains("Food ") && !lines[2].isBlank() && !INTERNAL.matcher(text).find()
                ? "" : "label content";
    }

    private void send(Minecraft mc, String tail, String... expected) {
        packet(mc, "command " + tail, "minebot " + tail, expected);
    }

    private void packet(Minecraft mc, String label, String command, String... expected) {
        steps.add(new Step(label + " #" + steps.size(), () -> {
            if (!sent) {
                replies = "";
                system.clear(); // Only messages from this operation may satisfy its lifecycle checks.
                sent = true;
                mc.getConnection().sendCommand(command);
            }
            for (var text : expected) if (!replies.contains(text)) return false;
            return true;
        }));
    }

    private static StringReader reader(String command) {
        var reader = new StringReader(command);
        reader.skip(); // Match vanilla's leading slash and cursor offsets.
        return reader;
    }

    /** Render the real chat widget, supersede a pending name request, and use Minecraft's Tab handler. */
    private void exerciseChat(Minecraft mc) {
        steps.add(new Step("open chat", () -> {
            chat = new InputProbe();
            ProbeApi.show(mc, chat);
            return true;
        }));
        for (int i = 0; i < 50; i++) {
            String gap = i % 2 == 0 ? " " : "  ";
            boolean context = i % 8 >= 4;
            String prefix = "/minebot" + gap + (context ? "context" : "command") + gap;
            String verb = context ? "limit" : "follow";
            String input = i % 4 < 2 ? prefix + verb.substring(0, 2) : prefix + verb + gap + "At";
            String expected = i % 4 < 2 ? prefix + verb : prefix + verb + gap + "Atlas";
            steps.add(new Step("chat Tab " + (i + 1), () -> {
                if (tabTicks++ == 0) {
                    chat.type("/minebot talk s");
                    chat.type("/minebot ");
                    chat.type(input);
                    return false;
                }
                CommandProbeApi.tab(chat);
                if (chat.value().equals(input)) return false; // Waiting for the current request or first Tab.
                check(chat.value().equals(expected), "stale or incorrect chat completion");
                tabTicks = 0;
                return true;
            }));
        }
        steps.add(new Step("close chat", () -> {
            chat.type("");
            chat.onClose();
            chat = null;
            return true;
        }));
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
                            check(expected.remove(item.apply(input)), "unexpected completion " + item.apply(input));
                        check(expected.isEmpty(), "missing completions " + expected);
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
        var dispatcher = new CommandDispatcher<CommandSourceStack>();
        try {
            Class.forName("dev.minebot.command.MineBotCommand").getMethod("register", CommandDispatcher.class)
                    .invoke(null, dispatcher);
            String input = "minebot context limit Atlas 8192";
            // Invoke the registered handler with each live source. A standalone Brigadier dispatcher
            // lacks the ParseContext that current Minecraft supplies for target arguments in packets.
            var command = dispatcher.findNode(List.of("minebot", "context", "limit", "target", "count")).getCommand();
            var console = new CommandContextBuilder<>(dispatcher, target.createCommandSourceStack(), dispatcher.getRoot(), 0);
            check(command.run(console.withCommand(command).build(input)) == 0, "console changed context");
            for (var actor : actors) if (actor != host)
                check(command.run(new CommandContextBuilder<>(dispatcher, actor.createCommandSourceStack(),
                        dispatcher.getRoot(), 0).withCommand(command).build(input)) == 0, "companion changed context");
        } catch (ReflectiveOperationException | CommandSyntaxException failure) {
            throw new ProbeFailure("context authority check failed");
        }
        for (var actor : actors) {
            for (String op : List.of("", "admin ", "admin limit ", "talk ", "context status ", "context limit ")) {
                var result = CommandProbeApi.server(actor, reader("/minebot " + op)).getNow(null);
                check(result != null, "incomplete server suggestions");
                var expected = switch (op) {
                    case "" -> Set.of(FULL);
                    case "admin " -> Set.of("limit");
                    case "admin limit " -> actor == host ? Set.of(host.nameAndId().name()) : Set.<String>of();
                    default -> actor == host ? Set.of("Atlas", "stop", "all") : Set.<String>of();
                };
                var actual = new HashSet<String>();
                for (var item : result.getList()) actual.add(item.getText());
                check(actual.equals(expected), "wrong server scope for " + op);
            }
        }
    }

    /** Probe JAR has no mod compile dependency. Inspect public counters and ticket identity on the server only. */
    private Inspection inspect() {
        try {
            var manager = ((Optional<?>) Class.forName("dev.minebot.MineBot")
                    .getMethod("sessions", MinecraftServer.class).invoke(null, target)).orElseThrow();
            var stats = manager.getClass().getMethod("stats").invoke(manager);
            var snapshot = stats.getClass().getMethod("snapshot").invoke(stats);
            for (String field : List.of("requests", "transports")) {
                var counts = snapshot.getClass().getMethod(field).invoke(snapshot);
                check((long) counts.getClass().getMethod("attempts").invoke(counts) == 0, "unexpected " + field);
            }
            return new Inspection(manager, (long) snapshot.getClass().getMethod("commands").invoke(snapshot));
        } catch (ReflectiveOperationException failure) {
            throw new ProbeFailure("model metrics inspection failed");
        }
    }

    private Object activeFollow() {
        var manager = inspect().manager();
        try {
            var registry = manager.getClass().getMethod("registry").invoke(manager);
            var ids = (List<?>) registry.getClass().getMethod("resolve", UUID.class, String.class)
                    .invoke(registry, owner, "stop");
            var id = ids.getFirst();
            var slot = ((Optional<?>) manager.getClass().getMethod("task", id.getClass())
                    .invoke(manager, id)).orElseThrow();
            return ((Optional<?>) slot.getClass().getMethod("active").invoke(slot)).orElseThrow();
        } catch (ReflectiveOperationException failure) {
            throw new ProbeFailure("follow task inspection failed");
        }
    }
}
