package dev.minebot.preview;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.DeathScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.world.damagesource.DamageTypes;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.monster.skeleton.Skeleton;
import net.minecraft.world.entity.projectile.arrow.Arrow;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.level.storage.LevelData;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/** Runs only in a disposable, explicitly marked instance. No production compile dependency. */
public final class PreviewProbe implements ClientModInitializer {
    private enum Phase {
        TITLE, LOAD, TYPO, QUERY, JOIN, MOVE_HOST, FOLLOW, STATUS, STOP, SETTLE, REST,
        RENAME, SEED, LEAVE, OLD_ALIAS, REJOIN, REOPEN, RESTORE, VERIFY, FINISH,
        SETUP, LIMIT, CREATE, TEAM, PAUSED, TEAM_STOP, FREEZE, THAW,
        INDIRECT, CANCEL, DUPLICATE, DAMAGE, DEATH, RESPAWN, KEEP_DEATH, KEEP_RESPAWN, RETURN_B, STATUS_B,
        STAND_NEAR, AIM, ACTIVE_TASK, BEFORE_LAN, LAN_STATUS, REAUTHORIZE, OLD_CONFIRM, FRESH_FOLLOW, FRESH_STATUS,
        VISIT, VISIT_STATUS, COLLISION, CONFLICT_JOIN, GUEST_GONE, RECOVER, RECOVER_JOIN,
        AIR, NO_FLOOR, CLEARING, PORTAL_FOLLOW, PORTAL_DENIED, CATCH_UP, VOLLEY, HOST_DEATH, HOST_RESPAWN,
        NETHER, DIMENSION_CHECK, BACK, BACK_REJOIN
    }

    private enum Fixture {
        MOVE_HOST, SEED, DAMAGE, KILL, KEEP_KILL, STAND_NEAR, ALLOW_WORK, BRIDGE, BEFORE_LAN, REAUTHORIZE,
        VISITOR, COLLIDE, DEPART, AIR, CLEARING, PORTAL, FAR_HOST, VOLLEY, KILL_HOST, NETHER, BACK
    }
    private record Bot(UUID id, Vec3 pos, float hp, int food, int diamonds, int cobble, boolean moving) {}
    private record Frame(MinecraftServer server, int tick, Vec3 host, Bot bot, int dropped, boolean cheats,
                         boolean alive, ResourceKey<Level> dimension, int companions) {}

    private static final String A = "MineBotProbeA";
    private static final String B = "MineBotProbeB";
    private static final int ROUNDS = 10;
    private static final int BRIDGE_ROUND = ROUNDS - 2;
    // Invoke only the installed pre-publication handler. Never call the networking method itself.
    private void beforeLan(MinecraftServer server, UUID companion, boolean client) throws ReflectiveOperationException {
        check(server.isSameThread() != client && Minecraft.getInstance().isSameThread() == client,
                "unexpected publication thread");
        check(!server.isPublished(), "unexpected LAN publication");
        var target = (IntegratedServer) server;
        var handler = java.util.Arrays.stream(IntegratedServer.class.getDeclaredMethods())
                .filter(m -> m.getName().contains("minebot$beforePublish"))
                .findFirst().orElseThrow(() -> new IllegalStateException("missing client guard"));
        handler.setAccessible(true);
        departed = null;
        ProbeApi.beforePublish(handler, target);
        check(!companion.equals(departed), "publication handler removed the original companion");
        check(!server.isPublished(), "unexpected LAN publication");
        server.executeBlocking(() -> {
            check(originalBody != null && server.getPlayerList().getPlayer(companion) == originalBody
                    && server.overworld().getEntity(companion) == originalBody
                    && !originalBody.isRemoved() && !originalBody.hasDisconnected()
                    && originalBody.zza == 0 && originalBody.xxa == 0, "body replaced or input still active");
            check(originalConnection != null && originalBody.connection == originalConnection
                    && originalConnection.player == originalBody, "companion connection replaced");
            LanFixture.verifyWaiting(server.getPlayerList().getPlayer(server.getSingleplayerProfile().id()));
        });
        log((client ? "client" : "server") + " pre-publication handler kept original body without opening a port");
    }

    private final String mode = System.getProperty("minebot.probe", "");
    private final boolean natural = mode.equals("natural");
    private final Set<String> created = new HashSet<>();
    private final AtomicReference<Fixture> request = new AtomicReference<>();
    private final LanFixture lan = new LanFixture();
    private volatile Frame frame;
    private volatile String fault;
    private volatile Path world;
    private volatile boolean ended;
    private Path root;
    private Phase phase = Phase.TITLE;
    private long started;
    private int sinceTick;
    private int rounds;
    private volatile UUID identity;
    private volatile boolean multiple;
    private volatile boolean verifyResumedStop;
    private UUID second;
    private String secondAlias = "MineBot";
    private volatile UUID departed;
    private ServerPlayer originalBody; // Server thread only, cleared on LEAVE.
    private ServerGamePacketListenerImpl originalConnection;
    private ServerPlayer previousHost; // Server thread only, from lethal damage until the next transfer.
    private Bot beforeSwitch;
    private String activeReceipt;
    private volatile Vec3 respawn;
    private volatile Vec3 deathSite;
    private Vec3 origin;
    private volatile Vec3 saved;
    private volatile Vec3 clearing;
    private Vec3 farSite, returnPoint; // Server thread only.
    private Entity animalControl;
    private Vec3 catchUpTarget, lastBotSpot; // Sample consecutive server ticks, independently of rendering.
    private int catchUpTicks;
    private volatile int catches;
    private static final int SPACING = 90;
    private Skeleton skeleton;
    private Arrow arrow;
    private ServerPlayer target;
    private int launched, firstImpact;
    private volatile int hits;
    private volatile int impactTick;
    private volatile String deathLine;
    private boolean quietWindow;
    private String unexpected = "";
    private String replies = "";

    @Override
    public void onInitializeClient() {
        if (!Set.of("title", "smoke", "full", "natural").contains(mode)) return;
        root = FabricLoader.getInstance().getGameDir().toAbsolutePath().normalize();
        if (!marked()) return;
        check(mode.equals("title") || FabricLoader.getInstance().isModLoaded("minebot"), "MineBot required");
        log("start " + mode);
        started = System.nanoTime();
        ClientTickEvents.END_CLIENT_TICK.register(this::client);
        ServerTickEvents.END_SERVER_TICK.register(this::server);
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> lan.joined(handler.player));
        ServerPlayerEvents.LEAVE.register(player -> {
            departed = player.getUUID();
            if (player == originalBody) {
                originalBody = null;
                originalConnection = null;
            }
            lan.left(player);
        });
        ClientReceiveMessageEvents.GAME.register((message, overlay) -> {
            if (world == null) return;
            String line = message.getString().replace('\n', ' ');
            String lower = line.toLowerCase(Locale.ROOT);
            if (quietWindow && (lower.contains("warning!") || lower.contains("incoming damage")
                    || lower.contains("minebot") || lower.contains("watch out for "))) unexpected += "\n" + line;
            if (overlay) return;
            log("game " + line);
            replies += "\n" + line;
        });
    }

    private boolean marked() {
        return Files.isRegularFile(root.resolve(".minebot-probe"), LinkOption.NOFOLLOW_LINKS);
    }

    private static void log(String line) {
        System.out.println("C1_PROBE " + line);
    }

    private static void check(boolean ok, String reason) {
        if (!ok) throw new IllegalStateException(reason);
    }

    private void advance(Phase next) {
        phase = next;
        started = System.nanoTime();
        Frame observed = frame;
        sinceTick = observed == null ? 0 : observed.tick;
        log("phase " + next + " tick=" + sinceTick);
    }

    private void command(Minecraft mc, String args, Phase next) {
        send(mc, next, "minebot " + args);
    }

    private void send(Minecraft mc, Phase next, String... commands) {
        check(!quietWindow, "command during arrow/death/respawn sequence");
        check(mc.hasSingleplayerServer() && mc.getSingleplayerServer() == frame.server && !frame.server.isPublished()
                && mc.getConnection().getConnection().isMemoryConnection() && marked(), "unsafe command target");
        replies = "";
        advance(next);
        for (String command : commands) {
            log("client /" + command);
            mc.getConnection().sendCommand(command);
        }
    }

    private void switchTo(Minecraft mc, String name) throws IOException {
        advance(Phase.REOPEN);
        world = null;
        mc.disconnectFromWorld(ClientLevel.DEFAULT_QUIT_MESSAGE);
        load(mc, name);
    }

    private void load(Minecraft mc, String name) throws IOException {
        boolean cheats = name.equals(B);
        boolean create = !created.contains(name);
        Path saves = mc.getLevelSource().getBaseDir().toAbsolutePath().normalize();
        check(marked() && saves.equals(root.resolve("saves"))
                && saves.toRealPath().equals(root.toRealPath().resolve("saves")), "unexpected saves location");
        Path path = saves.resolve(name);
        if (create) {
            check(Files.notExists(path, LinkOption.NOFOLLOW_LINKS) && created.add(name),
                    "new disposable world required");
        } else {
            check(created.contains(name) && path.toRealPath().equals(saves.toRealPath().resolve(name)),
                    "will only reopen a world created by this process");
        }
        frame = null;
        world = path;
        advance(Phase.LOAD);
        log((create ? "create " : "reopen ") + name + " cheats=" + cheats);
        var flow = mc.createWorldOpenFlows();
        if (create) {
            var settings = ProbeApi.settings(name, cheats);
            var preset = natural ? WorldPresets.NORMAL : WorldPresets.FLAT;
            flow.createFreshLevel(name, settings, new WorldOptions(2604001L, natural, false),
                    registries -> registries.lookupOrThrow(Registries.WORLD_PRESET)
                            .getOrThrow(preset).value().createWorldDimensions(), new TitleScreen());
        } else {
            flow.openWorld(name, () -> fault = "reopen cancelled");
        }
    }

    private void client(Minecraft mc) {
        if (ended) return;
        try {
            if (fault != null) throw new IllegalStateException(fault);
            long seconds = (System.nanoTime() - started) / 1_000_000_000L;
            boolean loading = phase == Phase.TITLE || phase == Phase.LOAD || phase == Phase.NETHER || phase == Phase.BACK;
            if (seconds > (loading ? 120 : phase == Phase.VOLLEY ? 90 : 25)) {
                throw new IllegalStateException("timeout screen=" + (ProbeApi.screen(mc) == null
                        ? "none" : ProbeApi.screen(mc).getClass().getSimpleName()) + " frame=" + frame);
            }
            if (phase == Phase.TITLE) {
                if (!(ProbeApi.screen(mc) instanceof TitleScreen) || ProbeApi.hasOverlay(mc)
                        || !mc.isGameLoadFinished()) return;
                check(mc.gameDirectory.toPath().toAbsolutePath().normalize().equals(root)
                        && marked() && mc.level == null && !mc.hasSingleplayerServer(), "unexpected instance");
                if (mode.equals("title")) {
                    finish(mc, null);
                    return;
                }
                mc.options.pauseOnLostFocus = false;
                load(mc, A);
                return;
            }
            Frame f = frame;
            if (f == null || mc.player == null || mc.level == null || mc.getConnection() == null
                    || mc.getSingleplayerServer() != f.server) return;
            if (phase == Phase.SETUP && ProbeApi.screen(mc) != null) {
                verifySetup(mc, ProbeApi.screen(mc));
                return;
            }
            if (phase == Phase.PAUSED && ProbeApi.screen(mc) != null) {
                if (mc.isPaused() && f.server.isPaused()) stopFromPanel(mc, ProbeApi.screen(mc));
                return;
            }
            if (ProbeApi.screen(mc) != null && !(phase == Phase.HOST_DEATH && ProbeApi.screen(mc) instanceof DeathScreen))
                return;
            if (natural) runNatural(mc, f);
            else run(mc, f);
        } catch (Exception error) {
            finish(mc, phase + " " + error);
        }
    }

    private void finish(Minecraft mc, String reason) {
        ended = true;
        world = null;
        if (mc.level != null && mc.hasSingleplayerServer()) mc.disconnectFromWorld(ClientLevel.DEFAULT_QUIT_MESSAGE);
        System.out.println(reason == null ? "C1_PROBE_PASS " + mode : "C1_PROBE_FAIL " + mode + " " + reason);
        mc.stop();
    }

    private void run(Minecraft mc, Frame f) throws IOException, ReflectiveOperationException {
        Bot b = f.bot;
        int age = f.tick - sinceTick;
        UUID expected = f.cheats ? second : identity;
        boolean bridge = f.cheats && rounds == BRIDGE_ROUND;
        if (b != null && expected != null) check(expected.equals(b.id), "changed bot identity");
        switch (phase) {
            case LOAD -> {
                check(b == null, "unexpected auto-join");
                if (age < 15 || mc.player.tickCount < 10) return;
                log("server survival cheats=" + f.cheats);
                if (f.cheats && second == null) {
                    send(mc, Phase.INDIRECT, "execute as @s run minebot bot join MineBot");
                } else if (f.cheats) command(mc, "bot join " + alias(f), Phase.RETURN_B);
                else if (identity == null) command(mc, "bot join MineBto", Phase.TYPO);
                else command(mc, "bot join Atlas", Phase.RESTORE);
            }
            case TYPO, QUERY -> {
                check(b == null && Files.notExists(world.resolve("minebot")), "unrequested creation");
                if (age < 10) return;
                if (phase == Phase.TYPO) command(mc, "bot status MineBot", Phase.QUERY);
                else command(mc, "bot join MineBot", Phase.JOIN);
            }
            case JOIN -> {
                if (b == null || !visible(mc, b, "")) return;
                identity = b.id;
                origin = b.pos;
                check(origin.distanceTo(f.host) < 6, "unsafe spawn distance");
                log("server joined survival non-op " + b);
                request.set(Fixture.MOVE_HOST);
                advance(Phase.MOVE_HOST);
            }
            case MOVE_HOST -> {
                if (origin.distanceTo(f.host) > 9) command(mc, "command follow MineBot", Phase.FOLLOW);
            }
            case FOLLOW -> {
                if (b == null || origin.distanceTo(f.host) - b.pos.distanceTo(f.host) < 1
                        || !visible(mc, b, "Following")) return;
                log("server approach=" + (origin.distanceTo(f.host) - b.pos.distanceTo(f.host)));
                command(mc, "bot status MineBot", Phase.STATUS);
            }
            case STATUS -> {
                if (replies.contains("HP ") && replies.contains("Food ") && replies.contains("Following"))
                    command(mc, "command stop MineBot", Phase.STOP);
            }
            case STOP -> {
                if (replies.toLowerCase(Locale.ROOT).contains("stopped")) advance(Phase.SETTLE);
            }
            case SETTLE -> {
                if (age < 1) return;
                check(b != null && !b.moving, "inputs active after stop");
                if (age < 10) return;
                saved = b.pos;
                advance(Phase.REST);
            }
            case REST -> {
                check(b != null && !b.moving && saved.distanceTo(b.pos) < 0.05, "stop drift");
                if (age >= 12) command(mc, "bot rename MineBot Atlas", Phase.RENAME);
            }
            case RENAME -> {
                if (!replies.contains("Atlas")) return;
                request.set(Fixture.SEED);
                advance(Phase.SEED);
            }
            case SEED -> {
                if (b == null || b.diamonds != 7) return;
                saved = b.pos;
                log("server baseline " + b);
                command(mc, "bot leave Atlas", Phase.LEAVE);
            }
            case LEAVE -> {
                if (b == null && age >= 8) command(mc, "bot join MineBot", Phase.OLD_ALIAS);
            }
            case OLD_ALIAS -> {
                check(b == null, "old alias admitted");
                if (age >= 10) command(mc, "bot join Atlas", Phase.REJOIN);
            }
            case REJOIN, RESTORE -> {
                if (b == null || !visible(mc, b, "")) return;
                restored(b);
                log("server " + phase + " " + b);
                if (phase == Phase.REJOIN) switchTo(mc, A);
                else command(mc, "bot status Atlas", Phase.VERIFY);
            }
            case VERIFY -> {
                restored(b);
                if (!replies.contains("Atlas") || !replies.contains("HP ") || age < 10) return;
                check(!replies.contains("Following"), "task replayed");
                if (mode.equals("smoke")) command(mc, "config model setup", Phase.SETUP);
                else if (rounds == 0 || rounds == ROUNDS - 2) {
                    request.set(rounds == 0 ? Fixture.STAND_NEAR : Fixture.ALLOW_WORK);
                    advance(Phase.STAND_NEAR);
                } else switchTo(mc, B);
            }
            case SETUP, PAUSED -> { /* the client screen handler completes this phase */ }
            case LIMIT -> {
                if (!replies.contains("Registered 1 / 2")) return;
                multiple = true;
                command(mc, "bot create Nova", Phase.CREATE);
            }
            case CREATE -> {
                if (f.companions == 2 && age >= 8) command(mc, "command follow Atlas,Nova", Phase.TEAM);
            }
            case TEAM -> {
                if (f.companions != 2 || !replies.contains("Atlas") || !replies.contains("Nova")) return;
                ProbeApi.show(mc, new PauseScreen(true));
                advance(Phase.PAUSED);
            }
            case TEAM_STOP -> {
                if (!replies.toLowerCase(Locale.ROOT).contains("stopped") || !replies.contains("Nova")
                        || !replies.contains("Atlas") || age < 3) return;
                check(!verifyResumedStop && b != null && !b.moving && f.companions == 2, "paused stop failed");
                command(mc, "admin limit " + mc.player.getUUID() + " reset", Phase.FREEZE);
            }
            case FREEZE -> {
                if (!replies.contains("Registered 2 / 1") || f.companions != 1 || b == null) return;
                check(b.id.equals(identity), "freeze ignored registration order");
                command(mc, "admin limit " + mc.player.getUUID() + " 2", Phase.THAW);
            }
            case THAW -> {
                check(f.companions == 1 && b != null && b.id.equals(identity), "unexpected automatic thaw admission");
                if (age >= 15 && replies.contains("Registered 2 / 2")) command(mc, "bot leave all", Phase.FINISH);
            }
            case INDIRECT -> {
                check(b == null && Files.notExists(world.resolve("minebot")), "indirect command admitted");
                if (age >= 12) send(mc, Phase.CANCEL, "minebot bot join MineBot", "minebot bot leave MineBot");
            }
            case CANCEL -> {
                if (age < 10) return;
                check(b == null, "cancelled admission replayed");
                if (age >= 35) send(mc, Phase.DUPLICATE, "minebot bot join MineBot", "minebot bot join MineBot");
            }
            case DUPLICATE -> {
                if (age < 12 || b == null || !visible(mc, b, "")) return;
                check(!b.id.equals(identity) && b.hp == 20 && b.diamonds == 0, "world data leaked");
                second = b.id;
                log("server second survival non-op " + b);
                request.set(Fixture.DAMAGE);
                advance(Phase.DAMAGE);
            }
            case DAMAGE -> {
                if (b == null || b.hp >= 20) return;
                check(b.hp > 0 && b.diamonds == 3, "damage fixture missing");
                log("server damaged " + b);
                request.set(Fixture.KILL);
                advance(Phase.DEATH);
            }
            case DEATH -> {
                if (age < 25 || b == null || b.hp <= 0) return;
                check(f.dropped == 3, "missing or duplicated death drop");
                log("automatic respawn diamonds=" + f.dropped);
                advance(Phase.RESPAWN);
            }
            case RESPAWN, KEEP_RESPAWN, RETURN_B -> {
                if (b == null || !visible(mc, b, "")) return;
                // Vanilla 26.4 creates a forced respawn at y+0.1 before the body settles.
                double height = b.pos.y() - respawn.y();
                check(b.hp == 20 && b.food == 20 && b.pos.subtract(respawn).horizontalDistanceSqr() < 1e-8
                        && height >= -1e-6 && height <= 0.100001
                        && b.diamonds == (phase == Phase.RESPAWN ? 0 : 5) && f.dropped == 3
                        && b.cobble == (rounds >= BRIDGE_ROUND ? 1 : 0), "bad respawn " + f);
                log("server " + phase + " " + b + " dropped=" + f.dropped);
                if (phase == Phase.RESPAWN) {
                    request.set(Fixture.KEEP_KILL);
                    advance(Phase.KEEP_DEATH);
                } else command(mc, "bot status " + alias(f), Phase.STATUS_B);
            }
            case KEEP_DEATH -> {
                if (age < 25 || b == null || b.hp <= 0) return;
                check(f.dropped == 3, "keepInventory added drops or removed earlier drops");
                advance(Phase.KEEP_RESPAWN);
            }
            case STATUS_B -> {
                if (!replies.contains(alias(f)) || !replies.contains("HP ")) return;
                check(!replies.contains("Following"), "second world replayed old task");
                if (rounds == ROUNDS) {
                    log("private reopen after client publication guard restored companion");
                    finish(mc, null);
                    return;
                }
                log("verified A->B " + ++rounds + "/" + ROUNDS);
                if (rounds == BRIDGE_ROUND) {
                    request.set(Fixture.BRIDGE);
                    advance(Phase.STAND_NEAR);
                } else if (rounds == 1 || rounds >= ROUNDS - 1) {
                    request.set(rounds == 1 ? Fixture.STAND_NEAR : Fixture.ALLOW_WORK);
                    advance(Phase.STAND_NEAR);
                } else switchTo(mc, A);
            }
            case STAND_NEAR -> {
                if (age < 2 || request.get() != null || b == null || b.pos.distanceTo(f.host) >= 3) return;
                if (!bridge) command(mc, "command follow " + alias(f), Phase.ACTIVE_TASK);
                else if (mc.player.position().distanceTo(f.host) < 0.01) {
                    // The top of the grass lip is 2.5 blocks east and 1.62 below the host's eyes.
                    mc.player.setYRot(-90);
                    mc.player.setXRot(33);
                    advance(Phase.AIM);
                }
            }
            case AIM -> {
                if (age >= 5) command(mc, "command bridge MineBot 1", Phase.ACTIVE_TASK);
            }
            case ACTIVE_TASK -> {
                if (b == null || !visible(mc, b, bridge ? "Awaiting confirmation" : "Following")) return;
                if (bridge && !replies.contains("/minebot command confirm MineBot")) return;
                if (rounds == 1) switchTo(mc, A);
                else {
                    beforeSwitch = b;
                    activeReceipt = receipt(b);
                    check(activeReceipt.contains(" ACTIVE "), "missing active companion receipt");
                    if (rounds == ROUNDS || !f.cheats && rounds > 0) beforeLan(f.server, b.id, true);
                    else request.set(Fixture.BEFORE_LAN);
                    advance(Phase.BEFORE_LAN);
                }
            }
            case BEFORE_LAN -> {
                check(beforeSwitch.equals(b), "publication changed body, inventory or position " + b);
                if (age < 3 || request.get() != null) return;
                request.set(Fixture.MOVE_HOST);
                command(mc, "bot status " + alias(f), Phase.LAN_STATUS);
            }
            case LAN_STATUS -> {
                check(beforeSwitch.equals(b) && !b.id.equals(departed), "old follow resumed or body changed " + b);
                if (age < 25 || !replies.contains("HP ") || !replies.contains(alias(f))) return;
                check(b.pos.distanceTo(f.host) > 9 && replies.contains("Waiting") && !replies.contains("Following")
                        && !replies.contains("Request pending") && activeReceipt.equals(receipt(b)),
                        "publication did not cancel work or changed the active receipt");
                log("publication idle, unchanged inventory and receipt cheats=" + f.cheats + " " + b);
                request.set(bridge ? Fixture.REAUTHORIZE : Fixture.STAND_NEAR);
                advance(bridge ? Phase.REAUTHORIZE : Phase.FRESH_FOLLOW);
            }
            case REAUTHORIZE -> {
                if (age >= 3 && request.get() == null) command(mc, "command confirm MineBot", Phase.OLD_CONFIRM);
            }
            case OLD_CONFIRM -> {
                check(beforeSwitch.equals(b) && b.cobble == 1, "old bridge continued");
                if (age < 12 || !replies.contains("No valid bridge preview")) return;
                check(mc.level.isEmptyBlock(BlockPos.containing(b.pos).below().east(6)), "stale bridge placed");
                log("bridge confirmation refused after publication and renewed work permission");
                request.set(Fixture.STAND_NEAR);
                advance(Phase.FRESH_FOLLOW);
            }
            case FRESH_FOLLOW -> {
                check(beforeSwitch.equals(b), "unexpected movement before new order");
                if (b.pos.distanceTo(f.host) < 3) command(mc, "command follow " + alias(f), Phase.FRESH_STATUS);
            }
            case FRESH_STATUS -> {
                check(beforeSwitch.equals(b) && !b.id.equals(departed), "body changed accepting fresh order");
                if (!visible(mc, b, "Following")) return;
                log("fresh follow accepted after publication guard");
                if (rounds == ROUNDS) {
                    request.set(Fixture.VISITOR);
                    advance(Phase.VISIT);
                } else switchTo(mc, f.cheats ? A : B);
            }
            case VISIT -> {
                check(beforeSwitch.equals(b), "ordinary visitor changed the companion");
                if (age >= 10) command(mc, "bot status MineBot", Phase.VISIT_STATUS);
            }
            case VISIT_STATUS -> {
                check(beforeSwitch.equals(b), "visitor removed or changed the companion");
                if (!replies.contains("HP ")) return;
                check(replies.contains("Following"), "visitor stopped the host's follow");
                replies = "";
                request.set(Fixture.COLLIDE);
                advance(Phase.COLLISION);
            }
            case COLLISION -> {
                if (age < 6 || b != null || !replies.contains("identity conflict")
                        || !receipt(beforeSwitch).contains(" LEFT ")) return;
                check(second.equals(departed), "conflicting body did not leave");
                log("nickname collision saved original companion; conflicting visitor stayed online");
                command(mc, "bot join MineBot", Phase.CONFLICT_JOIN);
            }
            case CONFLICT_JOIN -> {
                check(b == null, "conflicting selector admitted");
                if (age < 12 || !replies.contains("identity conflict")) return;
                request.set(Fixture.DEPART);
                advance(Phase.GUEST_GONE);
            }
            case GUEST_GONE -> {
                check(b == null, "automatic join after visitor left");
                if (age < 12 || request.get() != null) return;
                command(mc, "bot rename MineBot Orion", Phase.RECOVER);
            }
            case RECOVER -> {
                check(b == null, "renaming alone joined the companion");
                if (replies.contains("Companion name set to Orion.")) {
                    secondAlias = "Orion";
                    command(mc, "bot join " + secondAlias, Phase.RECOVER_JOIN);
                }
            }
            case RECOVER_JOIN -> {
                if (b == null || !visible(mc, b, "Idle")) return;
                check(beforeSwitch.equals(b) && !activeReceipt.equals(receipt(b))
                        && receipt(b).contains(" ACTIVE "), "nickname recovery lost or cloned the body");
                log("host restored offline companion under Orion, same body UUID and inventory");
                switchTo(mc, B);
            }
            case FINISH -> {
                if (b == null && f.companions == 0 && age >= 8) finish(mc, null);
            }
            default -> throw new IllegalStateException("unexpected phase " + phase);
        }
    }

    private void verifySetup(Minecraft mc, Screen screen) {
        check(screen.getClass().getName().equals("dev.minebot.client.ModelScreen"), "wrong setup screen");
        var fields = screen.children().stream().filter(EditBox.class::isInstance).map(EditBox.class::cast).toList();
        check(fields.size() == 4, "missing setup inputs");
        var key = fields.get(2);
        fields.getFirst().setValue("https://example.invalid");
        key.insertText("canary");
        check(key.getValue().equals("******"), "unmasked setup key");
        fields.getFirst().setValue("https://other.invalid");
        check(key.getValue().isEmpty(), "changing the destination retained the draft");
        screen.onClose();
        check(!replies.contains("canary"), "setup contents reached chat");
        command(mc, "admin limit " + mc.player.getUUID() + " 2", Phase.LIMIT);
    }

    private void stopFromPanel(Minecraft mc, Screen panel) throws ReflectiveOperationException {
        boolean menu = panel instanceof PauseScreen;
        check(menu || panel.getClass().getName().equals("dev.minebot.client.MineBotScreen"), "wrong pause screen");
        String caption = menu ? "MineBot" : Component.translatable("minebot.stop_all").getString();
        var action = panel.children().stream().filter(Button.class::isInstance).map(Button.class::cast)
                .filter(button -> button.active && ProbeWidget.visible(button) && button.getMessage().getString().equals(caption))
                .findFirst().orElseThrow(() -> new IllegalStateException("Missing button " + caption));
        if (!menu) {
            var state = Class.forName("dev.minebot.client.PanelConnection").getMethod("state").invoke(null);
            check(state != null && (int) state.getClass().getMethod("online").invoke(state) == 2,
                    "unexpected number of companions on pause panel");
            replies = "";
            advance(Phase.TEAM_STOP);
            verifyResumedStop = true;
        }
        ProbeWidget.press(action);
        check(ProbeApi.screen(mc) != panel, "pause control did not respond");
    }

    private static void verifyStopped(MinecraftServer server, ServerPlayer host) throws ReflectiveOperationException {
        Object manager = ((Optional<?>) Class.forName("dev.minebot.MineBot").getMethod("sessions", MinecraftServer.class)
                .invoke(null, server)).orElseThrow();
        var registry = manager.getClass().getMethod("registry").invoke(manager);
        var ids = (List<?>) registry.getClass().getMethod("resolve", UUID.class, String.class)
                .invoke(registry, host.getUUID(), "Atlas,Nova");
        check(ids.size() == 2, "missing companion on first resumed tick");
        var bodies = new HashSet<UUID>();
        for (var id : ids) {
            var body = (ServerPlayer) ((Optional<?>) manager.getClass().getMethod("body", id.getClass())
                    .invoke(manager, id)).orElseThrow();
            check(bodies.add(body.getUUID()) && body.zza == 0 && body.xxa == 0,
                    "duplicate or moving companion on first resumed tick " + id);
            var slot = ((Optional<?>) manager.getClass().getMethod("task", id.getClass())
                    .invoke(manager, id)).orElseThrow();
            check(((Optional<?>) slot.getClass().getMethod("active").invoke(slot)).isEmpty()
                    && ((List<?>) slot.getClass().getMethod("plan").invoke(slot)).isEmpty()
                    && "stopped".equals(slot.getClass().getMethod("status").invoke(slot)),
                    "stale order on first resumed tick " + id);
        }
    }

    private String receipt(Bot b) throws IOException {
        return Files.readString(world.resolve("minebot").resolve(b.id + ".state"));
    }

    private String alias(Frame frame) {
        return frame.cheats ? secondAlias : "Atlas";
    }

    /** One ordinary world. Only the host dies and changes dimension. */
    private void runNatural(Minecraft mc, Frame f) {
        Bot b = f.bot;
        int age = f.tick - sinceTick;
        boolean home = f.dimension == Level.OVERWORLD && mc.level.dimension() == Level.OVERWORLD;
        if (identity != null && b != null) check(identity.equals(b.id), "changed companion after host transition");
        switch (phase) {
            case LOAD -> {
                check(!f.cheats && home && b == null, "unexpected natural world");
                if (age < 15 || mc.player.tickCount < 10) return;
                request.set(Fixture.AIR);
                advance(Phase.AIR);
            }
            case AIR -> {
                if (clearing == null || !aboveClearing(f.host) || !aboveClearing(mc.player.position())) return;
                // Gravity sync can arrive after teleport. Stop any residual descent while waiting for the refusal.
                mc.player.setDeltaMovement(Vec3.ZERO);
                log("no-floor host server=" + f.host + " client=" + mc.player.position());
                command(mc, "bot join MineBot", Phase.NO_FLOOR);
            }
            case NO_FLOOR -> {
                check(b == null && aboveClearing(f.host) && aboveClearing(mc.player.position()),
                        "unsafe admission or unstable no-floor fixture");
                if (!replies.contains("Find open ground")) return;
                check(replies.contains("registered but offline") && replies.contains("No safe ground"),
                        "no-floor failure did not distinguish registration from placement");
                request.set(Fixture.CLEARING);
                advance(Phase.CLEARING);
            }
            case CLEARING -> {
                check(b == null, "late join after no-floor rejection");
                if (age < 8 || f.host.distanceTo(clearing) > 0.01 || mc.player.position().distanceTo(clearing) > 0.01
                        || !mc.player.onGround() || !openPair(mc.level, BlockPos.containing(clearing), mc.player)) return;
                log("client host on natural clearing " + floor(mc.level, f.host));
                command(mc, "bot join MineBot", Phase.JOIN);
            }
            case JOIN -> {
                if (b == null || !mc.level.isLoaded(BlockPos.containing(b.pos)) || !visible(mc, b, "Idle")) return;
                identity = b.id;
                log("client natural floor " + floor(mc.level, b.pos));
                request.set(Fixture.SEED);
                advance(Phase.SEED);
            }
            case SEED -> {
                if (b != null && b.diamonds == 7) command(mc, "command follow MineBot", Phase.PORTAL_FOLLOW);
            }
            case PORTAL_FOLLOW -> {
                if (b == null || !visible(mc, b, "Following")) return;
                request.set(Fixture.PORTAL);
                advance(Phase.PORTAL_DENIED);
            }
            case PORTAL_DENIED -> {
                if (age < 12 || b == null || !visible(mc, b, "Stopped")) return;
                check(!b.moving && b.hp == 15 && b.food == 14 && b.diamonds == 7, "portal changed companion");
                saved = b.pos;
                command(mc, "bot leave MineBot", Phase.LEAVE);
            }
            case LEAVE -> {
                if (b == null && age >= 8) command(mc, "bot join MineBot", Phase.REJOIN);
            }
            case FOLLOW, ACTIVE_TASK -> {
                if (b == null || !visible(mc, b, "Following")) return;
                if (phase == Phase.FOLLOW) {
                    mc.player.setDeltaMovement(new Vec3(-0.055, 0, -0.046));
                    log("induced pre-existing horizontal velocity " + mc.player.getDeltaMovement());
                }
                request.set(phase == Phase.FOLLOW ? Fixture.FAR_HOST : Fixture.NETHER);
                advance(phase == Phase.FOLLOW ? Phase.CATCH_UP : Phase.NETHER);
            }
            case CATCH_UP -> {
                if (age < 12 || catches != 1 || b == null || b.pos.distanceToSqr(f.host) > 16
                        || mc.player.position().distanceToSqr(f.host) > 0.01 || !mc.player.onGround()
                        || !visible(mc, b, "Following")) return;
                replies = "";
                quietWindow = true;
                request.set(Fixture.VOLLEY);
                advance(Phase.VOLLEY);
            }
            case VOLLEY -> {
                check(home && f.alive && b != null && f.companions == 1, "unexpected death or missing companion");
                if (hits != 5 || f.tick - impactTick < 30 || mc.player.getHealth() != 15) return;
                check(replies.isBlank() && unexpected.isEmpty(), "owner damage spam " + replies + unexpected);
                check(visible(mc, b, "Following"), "follow lost before lethal arrow");
                log("five physical skeleton arrows over 360 ticks, host HP 15, zero injury messages");
                request.set(Fixture.KILL_HOST);
                advance(Phase.HOST_DEATH);
            }
            case HOST_DEATH -> {
                if (!(ProbeApi.screen(mc) instanceof DeathScreen screen) || !mc.player.isDeadOrDying() || f.alive
                        || hits != 6 || f.tick - impactTick < 25) return;
                restored(b);
                check(mc.player.getHealth() == 0 && deathLine.equals(replies.strip()) && unexpected.isEmpty(),
                        "expected only native arrow death message " + deathLine + " got " + replies + unexpected);
                String caption = Component.translatable("deathScreen.respawn").getString();
                var respawnButton = screen.children().stream().filter(Button.class::isInstance).map(Button.class::cast)
                        .filter(btn -> btn.active && ProbeWidget.visible(btn) && btn.getMessage().getString().equals(caption))
                        .findFirst().orElse(null);
                if (respawnButton == null) return;
                log("host death screen, original companion waiting, pressing vanilla respawn: " + deathLine);
                advance(Phase.HOST_RESPAWN);
                ProbeWidget.press(respawnButton);
            }
            case HOST_RESPAWN -> {
                check(b != null, "companion lost during host respawn");
                if (!home || !f.alive || !mc.player.isAlive() || !mc.player.onGround() || age < 90) return;
                if (catches != 2 || b.pos.distanceToSqr(f.host) > 16 || !visible(mc, b, "Following")) return;
                check(mc.player.getHealth() == 20 && deathLine.equals(replies.strip()) && unexpected.isEmpty(),
                        "unexpected host HP or late messages " + replies + unexpected);
                quietWindow = false;
                log("skeleton route six hits, native respawn HP 20, zero injury messages through 90 ticks");
                log("host respawn resumed follow without another command " + b);
                advance(Phase.ACTIVE_TASK);
            }
            case REJOIN, BACK_REJOIN -> {
                if (b == null || !visible(mc, b, phase == Phase.BACK_REJOIN ? "Waiting" : "Idle")) return;
                restored(b);
                log("server " + phase + " same companion, position and inventory " + b);
                if (phase == Phase.REJOIN) command(mc, "command follow MineBot", Phase.FOLLOW);
                else command(mc, "bot leave MineBot", Phase.FINISH);
            }
            case NETHER -> {
                if (f.dimension != Level.NETHER || mc.level.dimension() != Level.NETHER
                        || age < 15 || !mc.player.onGround()) return;
                restored(b);
                check(b.id.equals(identity), "wrong companion after dimension change");
                send(mc, Phase.DIMENSION_CHECK, "minebot bot status MineBot", "minebot command follow MineBot");
            }
            case DIMENSION_CHECK -> {
                if (!replies.contains("HP ") || !replies.contains("minecraft:overworld")
                        || !replies.contains("Meet in the same dimension first.")) return;
                restored(b);
                log("host in Nether, companion stopped in overworld, cross-level follow refused");
                request.set(Fixture.BACK);
                advance(Phase.BACK);
            }
            case BACK -> {
                if (!home || !f.alive || !mc.player.isAlive() || !mc.player.onGround() || age < 15) return;
                restored(b);
                check(b.id.equals(identity) && visible(mc, b, "Following"), "lost follow on return");
                command(mc, "command wait MineBot", Phase.BACK_REJOIN);
            }
            case FINISH -> {
                if (b == null && age >= 8) finish(mc, null);
            }
            default -> throw new IllegalStateException("unexpected natural phase " + phase);
        }
    }

    private boolean aboveClearing(Vec3 position) {
        return position.subtract(clearing).horizontalDistanceSqr() < 0.0001 && position.y() > clearing.y() + 32;
    }

    // World generation can leave animals even with SPAWN_MOBS off. Keep the two measured
    // sites clear of passive pushes without changing player physics or the skeleton volley.
    private static void isolateAnimals(Level level, Vec3 site) {
        var area = new AABB(site, site).inflate(6);
        for (var mob : level.getEntitiesOfClass(Mob.class, area, m -> m.getType().getCategory() == MobCategory.CREATURE)) {
            log("natural fixture isolated " + mob.getType() + " at " + mob.position() + " near " + site);
            mob.discard();
        }
    }

    private Vec3 farClearing(ServerPlayer host, ServerPlayer bot) {
        var level = host.level();
        for (var column : BlockPos.spiralAround(BlockPos.containing(clearing), 28, Direction.EAST, Direction.SOUTH)) {
            double gap = Vec3.atBottomCenterOf(column).subtract(clearing).horizontalDistanceSqr();
            if (gap < 18 * 18 || gap > 28 * 28 || !level.isLoaded(column)) continue;
            var feet = column.atY(level.getHeight(Heightmap.Types.WORLD_SURFACE, column));
            var target = Vec3.atBottomCenterOf(feet);
            if (target.distanceToSqr(bot.position()) >= 18 * 18 && openPair(level, feet, host)) return target;
        }
        throw new IllegalStateException("no loaded distant grass pair near " + clearing);
    }

    private void expectCatchUp(ServerPlayer host, ServerPlayer bot, Vec3 target) {
        var level = host.level();
        var feet = BlockPos.containing(target);
        check(level == bot.level() && openPair(level, feet, host)
                && level.getWorldBorder().isWithinBounds(new AABB(feet).inflate(5))
                && bot.position().distanceToSqr(target) >= 144, "unsafe or too close catch-up target " + target);
        for (int dx : new int[] {-5, 5}) for (int dz : new int[] {-5, 5})
            check(level.isLoaded(feet.offset(dx, 0, dz)), "unloaded catch-up area " + target);
        catchUpTarget = target;
        lastBotSpot = bot.position();
        catchUpTicks = 0;
        log("expect " + (catches == 0 ? "ordinary" : "respawn") + " catch-up from " + lastBotSpot + " to " + target);
    }

    private void observeCatchUp(ServerPlayer host, ServerPlayer bot) {
        if (lastBotSpot == null) return;
        if (!host.isAlive()) {
            check(bot.position().distanceToSqr(lastBotSpot) < 0.01, "companion moved during host death");
            return;
        }
        // A forced vanilla respawn starts 0.1 blocks above the floor until gravity settles.
        var offset = host.position().subtract(catchUpTarget);
        check(offset.horizontalDistanceSqr() < 1e-8 && offset.y() >= -1e-6 && offset.y() <= 0.100001,
                "unexpected host landing " + host.position());
        check(++catchUpTicks <= 12, "no prompt pet catch-up to " + catchUpTarget + " from " + bot.position());
        double jump = bot.position().distanceTo(lastBotSpot);
        lastBotSpot = bot.position();
        if (jump < 8) return;
        check(bot.level() == host.level() && bot.distanceToSqr(host) <= 16 && bot.level().noCollision(bot)
                && !bot.getBoundingBox().intersects(host.getBoundingBox()), "unsafe catch-up " + bot.position());
        log("server " + (catches == 0 ? "ordinary" : "respawn") + " catch-up jump=" + jump
                + " ticks=" + catchUpTicks + " floor=" + floor(bot.level(), bot.position()));
        lastBotSpot = null;
        catches++;
    }

    private static Vec3 findClearing(ServerPlayer host) {
        var level = host.level();
        for (var column : BlockPos.spiralAround(host.blockPosition(), 32, Direction.EAST, Direction.SOUTH)) {
            if (!level.isLoaded(column)) continue;
            var feet = column.atY(level.getHeight(Heightmap.Types.WORLD_SURFACE, column));
            if (feet.getY() + 50 > level.getMaxY() || !openPair(level, feet, host)) continue;
            // The rejection case must have no nearby ledge, even next to cliffs or tall trees.
            boolean clear = true;
            for (var near : BlockPos.spiralAround(feet, 4, Direction.EAST, Direction.SOUTH)) {
                if (!level.isLoaded(near) || level.getHeight(Heightmap.Types.WORLD_SURFACE, near) > feet.getY() + 24) {
                    clear = false;
                    break;
                }
            }
            if (clear) return Vec3.atBottomCenterOf(feet);
        }
        throw new IllegalStateException("no loaded natural grass pair within 32 blocks of " + host.blockPosition());
    }

    private static boolean openPair(Level level, BlockPos feet, Player host) {
        // A strict grass-only floor excludes leaves, liquids and hazardous surfaces. Keep the east spot for join.
        for (var pos : new BlockPos[] {feet, feet.east()}) {
            if (!level.isLoaded(pos) || !level.isEmptyBlock(pos) || !level.isEmptyBlock(pos.above())
                    || !level.isEmptyBlock(pos.above(2))) return false;
            var floor = pos.below();
            var state = level.getBlockState(floor);
            if (!state.is(Blocks.GRASS_BLOCK) || !state.isFaceSturdy(level, floor, Direction.UP)
                    || !state.isCollisionShapeFullBlock(level, floor)
                    || !level.getEntities(host, new AABB(pos).expandTowards(0, 1, 0)).isEmpty()) return false;
        }
        return true;
    }

    private static String floor(Level level, Vec3 position) {
        var feet = BlockPos.containing(position);
        var floor = feet.below();
        check(level.isLoaded(feet) && level.isEmptyBlock(feet) && level.isEmptyBlock(feet.above()),
                "unloaded or blocked spawn");
        var ground = level.getBlockState(floor);
        check(ground.isFaceSturdy(level, floor, Direction.UP) && ground.isCollisionShapeFullBlock(level, floor)
                && Vec3.atBottomCenterOf(feet).distanceToSqr(position) < 1e-8, "unsafe natural floor");
        return ground + " at " + floor;
    }

    private static TeleportTransition toNether(MinecraftServer server) {
        // Use the vanilla teleport path, targeting the bedrock roof without building a portal or changing blocks.
        return new TeleportTransition(server.getLevel(Level.NETHER), new Vec3(0.5, 128, 0.5), Vec3.ZERO,
                0, 0, TeleportTransition.PLACE_PORTAL_TICKET);
    }

    private void restored(Bot b) {
        check(b != null && b.hp == 15 && b.food == 14 && b.diamonds == 7
                && !b.moving && saved.distanceTo(b.pos) < 0.1, "restore mismatch " + b);
    }

    private boolean visible(Minecraft mc, Bot bot, String expected) {
        var player = mc.level.players().stream().filter(p -> p.getUUID().equals(bot.id)).findFirst().orElse(null);
        if (player == null || !ProbeApi.nativeTag(player, true)) return false;
        String alias = natural || phase == Phase.JOIN || phase == Phase.FOLLOW ? "MineBot"
                : bot.id.equals(identity) ? "Atlas" : secondAlias;
        var info = mc.getConnection().getPlayerInfo(bot.id);
        if (info == null || !alias.equals(ProbeApi.tabName(mc, info))) return false;
        var attachment = player.getAttachments().getNullable(net.minecraft.world.entity.EntityAttachment.NAME_TAG,
                0, player.getYRot());
        if (attachment == null) return false;
        var anchor = player.position().add(attachment).add(0, 0.6, 0);
        String text = null;
        for (var entity : mc.level.entitiesForRendering()) {
            if (!(entity instanceof Display.TextDisplay label) || label.textRenderState() == null
                    || label.position().distanceTo(anchor) > 0.85) continue;
            if (text != null) return false;
            text = label.textRenderState().text().getString();
        }
        if (text == null) return false;
        var lines = text.split("\n", -1);
        if (lines.length != 3 || !lines[0].equals(alias) || !lines[1].startsWith("HP ")
                || !lines[1].contains("Food ") || !lines[2].contains(expected)) return false;
        log("client overhead " + text.replace('\n', '/'));
        return true;
    }

    // Server thread. Spawn a real arrow above the host. Vanilla physics resolves the collision next tick.
    // Script only the launch, avoiding skeleton AI timing and horizontal knockback on uneven terrain.
    private void launchArrow(ServerPlayer host, int tick) {
        var level = host.level();
        check(host == target && host.isAlive() && host.getHealth() == 20 - hits && arrow == null,
                "unexpected arrow target or pre-hit health " + host.getHealth());
        skeleton = ProbeApi.skeleton(level);
        arrow = ProbeApi.arrow(level);
        check(skeleton != null && arrow != null, "failed to create skeleton or arrow");
        skeleton.setNoAi(true);
        skeleton.setNoGravity(true);
        skeleton.snapTo(host.position().add(0, 4, 0), 0, 90);
        check(level.addFreshEntity(skeleton), "skeleton admission failed");
        arrow.setOwner(skeleton);
        arrow.setNoGravity(true);
        arrow.snapTo(host.position().add(0, 2.45, 0), 0, 90);
        arrow.setDeltaMovement(new Vec3(0, -1, 0));
        arrow.setBaseDamage(hits == 5 ? 15 : 1);
        check(level.addFreshEntity(arrow) && arrow.getOwner() == skeleton, "arrow admission or ownership failed");
        launched = tick;
    }

    private void observeArrow(ServerPlayer host, ServerPlayer bot, int tick) {
        if (arrow == null) {
            if (hits > 0 && hits < 5 && tick == impactTick + SPACING - 1) launchArrow(host, tick);
            return;
        }
        var source = host.getLastDamageSource();
        check(tick == launched + 1 && host == target && arrow.isRemoved() && source != null
                        && source.is(DamageTypes.ARROW) && source.getDirectEntity() == arrow
                        && source.getEntity() == skeleton && arrow.getOwner() == skeleton,
                "missing vanilla skeleton-arrow impact tick=" + tick + " source=" + source + " HP=" + host.getHealth());
        int next = hits + 1;
        boolean lethal = next == 6;
        check(host.getHealth() == (lethal ? 0 : 20 - next) && host.isAlive() != lethal,
                "unexpected HP " + host.getHealth() + " at shot " + next);
        if (next == 1) firstImpact = tick;
        if (!lethal) check(tick == firstImpact + (next - 1) * SPACING, "incorrect shot spacing");
        else {
            check(previousHost == host && host.isDeadOrDying(), "expected dead original host");
            deathLine = source.getLocalizedDeathMessage(host).getString();
            expectCatchUp(host, bot, clearing);
        }
        log("physical hit=" + next + " tick=" + tick + " elapsed=" + (tick - firstImpact)
                + " arrow=" + arrow.getUUID() + " skeleton=" + skeleton.getUUID() + " hostHP=" + host.getHealth()
                + " bot=" + bot.getUUID() + " botHP=" + bot.getHealth() + " diamonds=" + bot.getInventory().countItem(Items.DIAMOND));
        skeleton.discard();
        skeleton = null;
        arrow = null;
        impactTick = tick;
        hits = next;
    }

    private void server(MinecraftServer server) {
        Path expected = world;
        if (ended || expected == null || fault != null) return;
        try {
            boolean cheats = B.equals(expected.getFileName().toString());
            check(marked() && server.isSingleplayer() && !server.isPublished()
                    && server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize().equals(expected)
                    && server.getWorldData().isAllowCommands() == cheats, "unexpected integrated world");
            var players = server.getPlayerList();
            // Keep random slimes and animals out of the repeated position/health checks.
            if (ProbeApi.rules(server).get(GameRules.SPAWN_MOBS))
                ProbeApi.rules(server).set(GameRules.SPAWN_MOBS, false, server);
            check(players.getPlayers().size() <= (lan.visiting() || multiple ? 3 : 2), "extra player");
            ServerPlayer host = null, bot = null;
            int companions = 0;
            for (var p : players.getPlayers()) {
                if (lan.isVisitor(p)) continue;
                if (server.isSingleplayerOwner(p.nameAndId())) host = p;
                else {
                    companions++;
                    check(p.getUUID().version() == 8 && p.gameMode() == GameType.SURVIVAL
                            && !players.isOp(p.nameAndId()) && !p.permissions().hasPermission(Permissions.COMMANDS_MODERATOR),
                            "unverified or privileged companion");
                    if (multiple && !p.getUUID().equals(identity)) continue;
                    check(bot == null, "duplicate companion");
                    bot = p;
                }
            }
            if (verifyResumedStop && !server.isPaused()) {
                check(host != null && companions == 2, "missing team on first resumed tick");
                verifyStopped(server, host);
                verifyResumedStop = false;
                log("Atlas and Nova stopped on first resumed tick=" + server.getTickCount());
            }
            if (host == null) return;
            check(host.gameMode() == GameType.SURVIVAL && players.isOp(host.nameAndId()) == cheats,
                    "unexpected survival host permissions");
            Fixture action = request.getAndSet(null);
            if (natural && clearing != null) {
                isolateAnimals(server.overworld(), clearing);
                if (farSite != null) isolateAnimals(server.overworld(), farSite);
            }
            if (catchUpTarget != null) {
                check(bot != null && bot == originalBody && bot.connection == originalConnection
                                && originalConnection.player == bot && server.overworld().getEntity(identity) == bot
                                && bot.isAlive() && !bot.hasDisconnected(),
                        "follow or host death removed or replaced the companion or its connection");
                check(bot.getHealth() == 15 && bot.getFoodData().getFoodLevel() == 14
                                && bot.getInventory().countItem(Items.DIAMOND) == 7
                                && bot.getInventory().getItem(3).is(Items.DIAMOND)
                                && bot.getInventory().getItem(3).getCount() == 7,
                        "follow or host death reset the companion's survival state");
                if (!host.isAlive()) check(bot.zza == 0 && bot.xxa == 0, "active input on host death screen");
                observeCatchUp(host, bot);
                observeArrow(host, bot, server.getTickCount());
            }
            if (action == Fixture.VISITOR) {
                lan.join(host, "Visitor");
            } else if (action == Fixture.COLLIDE) {
                lan.visitNether(host, toNether(server));
                log("visitor changed dimension without revoking host work");
                lan.leave(server);
                lan.join(host, "MINEBOT");
                check(players.getPlayer(bot.getUUID()) == null, "collision left the old body online");
                bot = null;
            } else if (action == Fixture.DEPART) {
                lan.leave(server);

            } else if (action == Fixture.AIR) {
                check(host.level() == server.overworld() && bot == null && !host.level().isFlat(), "unexpected spawn");
                clearing = findClearing(host);
                isolateAnimals(server.overworld(), clearing);
                log("server selected natural grass pair " + clearing);
                host.setNoGravity(true);
                host.setDeltaMovement(Vec3.ZERO);
                host.teleportTo(clearing.x(), clearing.y() + 48, clearing.z());
            } else if (action == Fixture.CLEARING) {
                var level = host.level();
                check(openPair(level, BlockPos.containing(clearing), host), "natural grass pair no longer safe");
                log("server host clearing " + floor(level, clearing));
                host.setDeltaMovement(Vec3.ZERO);
                host.teleportTo(clearing.x(), clearing.y(), clearing.z());
                host.setNoGravity(false);
                host.resetFallDistance();
            } else if (action == Fixture.BACK) {
                check(bot != null && bot.level() == server.overworld() && host.level().dimension() == Level.NETHER,
                        "unsafe host return");
                check(animalControl != null && animalControl.getRemovalReason() == Entity.RemovalReason.DISCARDED,
                        "control cow survived in the overworld while host was in the Nether");
                log("verified natural fixture isolated control cow while host was in the Nether");
                check(host.teleport(new TeleportTransition(server.overworld(), returnPoint, Vec3.ZERO,
                        0, 0, TeleportTransition.PLACE_PORTAL_TICKET)) != null, "overworld return rejected");
            }
            Bot snapshot = null;
            if (bot != null) {
                check(bot.gameMode() == GameType.SURVIVAL && !players.isOp(bot.nameAndId())
                        && !bot.permissions().hasPermission(Permissions.COMMANDS_MODERATOR), "bot privilege");
                check(bot.getUUID().version() == 8 && !bot.getUUID().equals(host.getUUID()),
                        "companion identity");
                if (action == Fixture.MOVE_HOST) {
                    host.teleportTo(bot.getX() + 12, bot.getY(), bot.getZ());
                } else if (action == Fixture.SEED) {
                    if (natural) {
                        check(!server.overworld().isFlat() && bot.level() == server.overworld()
                                && bot.distanceToSqr(host) <= 16 && bot.level().noCollision(bot)
                                && !bot.getBoundingBox().intersects(host.getBoundingBox()), "unsafe natural spawn");
                        log("server natural floor " + floor(bot.level(), bot.position()));
                    }
                    check(bot.getInventory().isEmpty(), "unexpected starting inventory");
                    bot.getFoodData().setFoodLevel(14);
                    bot.setHealth(15);
                    bot.getInventory().setItem(3, new ItemStack(Items.DIAMOND, 7));
                } else if (action == Fixture.PORTAL) {
                    check(bot.teleport(toNether(server)) == null && bot.level() == server.overworld()
                            && server.overworld().getEntity(bot.getUUID()) == bot, "companion portal not rejected");
                    log("companion denied Nether teleport, still in overworld");
                } else if (action == Fixture.FAR_HOST) {
                    originalBody = bot;
                    originalConnection = bot.connection;
                    farSite = farClearing(host, bot);
                    isolateAnimals(server.overworld(), farSite);
                    expectCatchUp(host, bot, farSite);
                    host.setDeltaMovement(Vec3.ZERO);
                    // Clear the client's velocity too, so the precise landing check also holds mid-stride.
                    host.connection.teleport(catchUpTarget.x(), catchUpTarget.y(), catchUpTarget.z(),
                            host.getYRot(), host.getXRot());
                    host.resetFallDistance();
                } else if (action == Fixture.VOLLEY) {
                    check(host.position().subtract(catchUpTarget).horizontalDistanceSqr() < 1e-8,
                            "unexpected host landing " + host.position());
                    check(bot == originalBody && host.level() == server.overworld() && hits == 0
                            && !cheats && catches == 1 && host.getHealth() == 20, "unexpected volley setup");
                    target = host;
                    host.getFoodData().setFoodLevel(14); // No natural healing between measured hits.
                    host.getAttribute(Attributes.KNOCKBACK_RESISTANCE).setBaseValue(1);
                    launchArrow(host, server.getTickCount());
                } else if (action == Fixture.KILL_HOST) {
                    check(hits == 5 && host == target && bot == originalBody, "lethal shot out of sequence");
                    LanFixture.allowWork(host);
                    previousHost = host;
                    saved = bot.position();
                    var level = host.level();
                    host.setRespawnPosition(new ServerPlayer.RespawnConfig(
                            LevelData.RespawnData.of(level.dimension(), BlockPos.containing(clearing), 0, 0), true), false);
                    host.getAttribute(Attributes.KNOCKBACK_RESISTANCE).setBaseValue(0);
                    launchArrow(host, server.getTickCount());
                } else if (action == Fixture.NETHER) {
                    check(previousHost != null && previousHost != host && previousHost.connection == host.connection
                                    && previousHost.getUUID().equals(host.getUUID()) && host.getHealth() == 20
                                    && previousHost == target && hits == 6,
                            "expected a new host entity on the original connection");
                    previousHost = null;
                    catchUpTarget = null;
                    LanFixture.allowWork(host); // Also verifies the host's previous death cleared its permit.
                    saved = bot.position();
                    returnPoint = host.position();
                    check(host.teleport(toNether(server)) != null, "host Nether teleport rejected");
                    check(LanFixture.work(host).equals("Off"), "host work survived dimension change");
                    // Exercise the next overworld sweep even on runs with no wild animals.
                    animalControl = BuiltInRegistries.ENTITY_TYPE.getValue(Identifier.withDefaultNamespace("cow"))
                            .create(server.overworld(), EntitySpawnReason.EVENT);
                    check(animalControl instanceof Mob, "control cow creation failed");
                    animalControl.snapTo(clearing.add(0, 3, 0), 0, 0);
                    check(server.overworld().addFreshEntity(animalControl) && !animalControl.isRemoved(),
                            "control cow admission failed");
                } else if (action == Fixture.REAUTHORIZE) {
                    LanFixture.allowWork(host);
                } else if (action == Fixture.STAND_NEAR || action == Fixture.ALLOW_WORK || action == Fixture.BRIDGE) {
                    if (action == Fixture.BRIDGE) {
                        var gap = bot.blockPosition().below().east(6);
                        check(cheats && bot.level().isFlat() && bot.level().isLoaded(gap)
                                && bot.level().getBlockState(gap).is(Blocks.GRASS_BLOCK)
                                && bot.level().removeBlock(gap, false), "unexpected bridge fixture");
                        bot.getInventory().setItem(14, new ItemStack(Items.COBBLESTONE));
                    }
                    if (action != Fixture.STAND_NEAR) {
                        if (cheats) ProbeApi.grantGuests((IntegratedServer) server, bot);
                        LanFixture.allowWork(host);
                    }
                    originalBody = bot;
                    originalConnection = bot.connection;
                    host.teleportTo(bot.getX() + 2.5, bot.getY(), bot.getZ());
                } else if (action == Fixture.BEFORE_LAN) {
                    beforeLan(server, bot.getUUID(), false);
                } else if (action == Fixture.DAMAGE) {
                    bot.getInventory().setItem(3, new ItemStack(Items.DIAMOND, 3));
                    bot.getFoodData().setFoodLevel(14);
                    check(bot.hurtServer(bot.level(), bot.level().damageSources().generic(), 4),
                            "damage rejected");
                } else if (action == Fixture.KILL || action == Fixture.KEEP_KILL) {
                    var level = bot.level();
                    if (action == Fixture.KEEP_KILL) {
                        ProbeApi.rules(server).set(GameRules.KEEP_INVENTORY, true, server);
                        bot.getInventory().setItem(3, new ItemStack(Items.DIAMOND, 5));
                    }
                    check(ProbeApi.rules(server).get(GameRules.KEEP_INVENTORY) == (action == Fixture.KEEP_KILL),
                            "unexpected death rule");
                    var point = host.blockPosition().north(6);
                    respawn = Vec3.atBottomCenterOf(point);
                    if (action == Fixture.KILL) deathSite = bot.position();
                    // The owner's point must win even when this bot has a different personal spawn.
                    host.setRespawnPosition(new ServerPlayer.RespawnConfig(
                            LevelData.RespawnData.of(level.dimension(), point, 0, 0), true), false);
                    bot.setRespawnPosition(new ServerPlayer.RespawnConfig(
                            LevelData.RespawnData.of(level.dimension(), point.east(5), 0, 0), true), false);
                    check(bot.hurtServer(level, level.damageSources().genericKill(), Float.MAX_VALUE),
                            "lethal damage rejected");
                    for (var item : level.getEntitiesOfClass(ItemEntity.class, bot.getBoundingBox().inflate(4))) {
                        if (item.getItem().is(Items.DIAMOND)) {
                            item.setDeltaMovement(Vec3.ZERO);
                            item.setPickUpDelay(1200);
                        }
                    }
                }
                snapshot = new Bot(bot.getUUID(), bot.position(), bot.getHealth(), bot.getFoodData().getFoodLevel(),
                        bot.getInventory().countItem(Items.DIAMOND), bot.getInventory().countItem(Items.COBBLESTONE),
                        bot.zza != 0 || bot.xxa != 0);
            }
            int dropped = 0;
            if (cheats && deathSite != null) {
                var area = new AABB(deathSite, deathSite).inflate(8);
                for (var item : host.level().getEntitiesOfClass(ItemEntity.class, area))
                    if (item.getItem().is(Items.DIAMOND)) dropped += item.getItem().getCount();
            }
            frame = new Frame(server, server.getTickCount(), host.position(), snapshot, dropped, cheats,
                    host.isAlive(), host.level().dimension(), companions);
        } catch (Exception error) {
            fault = "server " + error;
        }
    }
}
