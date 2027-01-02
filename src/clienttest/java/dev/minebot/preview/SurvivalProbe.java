package dev.minebot.preview;

import com.mojang.authlib.GameProfile;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.embedded.EmbeddedChannel;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.commands.arguments.EntityAnchorArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.Connection;
import net.minecraft.network.DisconnectionDetails;
import net.minecraft.network.PacketListener;
import net.minecraft.network.ProtocolInfo;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket;
import net.minecraft.network.protocol.game.ServerboundChatCommandPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerLoadedPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/** One fresh, marked, private instance per run. Add -Dminebot.probe.cheats=true for the operator case. */
public final class SurvivalProbe implements ClientModInitializer {
    private static final String NAME = "MineBotSurvival";
    private static final String PANEL = "dev.minebot.panel.HostControls";
    private static final String DENIED = "permitted work area";
    private static final String NO_PREVIEW = "No valid bridge preview.";
    private final boolean cheats = Boolean.getBoolean("minebot.probe.cheats");
    private final boolean damage = Boolean.getBoolean("minebot.damage");
    private ServerPlayer visitor;
    private Path root;
    private Path world;
    private long started;
    private boolean ended;
    private volatile MinecraftServer target;
    private volatile String outbound;
    private volatile String replies = "";
    private volatile String result;
    private Object idlePanel, preparingPanel;
    private volatile Object renamedPanel;

    // The course, inventory, block observations and panel actions belong to the integrated server thread.
    @FunctionalInterface private interface Action { void run() throws ReflectiveOperationException; }
    private record Step(String label, java.util.function.BooleanSupplier ready, Action action) {}
    private final ArrayDeque<Step> steps = new ArrayDeque<>();
    private int age;
    private ServerPlayer host;
    private ServerPlayer bot;
    private BlockPos start, ore, lip;
    private int breaks, uses;

    @Override
    public void onInitializeClient() {
        if (!"survival".equals(System.getProperty("minebot.probe"))) return;
        root = FabricLoader.getInstance().getGameDir().toAbsolutePath().normalize();
        if (!marked()) return;
        started = System.nanoTime();
        ClientTickEvents.END_CLIENT_TICK.register(this::client);
        ClientReceiveMessageEvents.GAME.register((message, overlay) -> {
            if (target == null || (overlay && !damage)) return;
            String line = message.getString().replace('\n', ' ');
            log("game " + line);
            replies += "\n" + line;
        });
        ServerTickEvents.END_SERVER_TICK.register(this::server);
        PlayerBlockBreakEvents.AFTER.register((level, player, pos, state, entity) -> {
            if (level.getServer() == target && player == bot) breaks++;
        });
        UseBlockCallback.EVENT.register((player, level, hand, hit) -> {
            if (!level.isClientSide() && level.getServer() == target && player == bot) {
                if (!player.isCrouching() || !player.getMainHandItem().is(Items.COBBLESTONE)
                        || hit.getDirection() != Direction.EAST || !hit.getBlockPos().equals(lip.east(uses)))
                    result = "invalid bridge use " + hit.getBlockPos();
                uses++;
            }
            return InteractionResult.PASS;
        });
    }

    private static void log(String line) { System.out.println("SURVIVAL_PROBE " + line); }

    private static void check(boolean ok, String reason) {
        if (!ok) throw new IllegalStateException(reason);
    }

    private boolean marked() {
        return Files.isRegularFile(root.resolve(".minebot-probe"), LinkOption.NOFOLLOW_LINKS);
    }

    private void create(Minecraft mc) throws IOException {
        Path saves = mc.getLevelSource().getBaseDir().toAbsolutePath().normalize();
        check(mc.gameDirectory.toPath().toAbsolutePath().normalize().equals(root)
                && mc.level == null && !mc.hasSingleplayerServer() && marked()
                && saves.equals(root.resolve("saves")) && saves.toRealPath().equals(root.toRealPath().resolve("saves")),
                "unexpected game or saves directory");
        try (var files = Files.list(saves)) {
            check(files.findAny().isEmpty(), "empty disposable saves directory required");
        }
        world = saves.resolve(NAME);
        check(Files.notExists(world, LinkOption.NOFOLLOW_LINKS), "new world required");
        mc.options.pauseOnLostFocus = false;
        var settings = ProbeApi.settings(NAME, cheats);
        log("create survival cheats=" + cheats);
        mc.createWorldOpenFlows().createFreshLevel(NAME, settings, new WorldOptions(2604001L, false, false),
                registries -> registries.lookupOrThrow(Registries.WORLD_PRESET)
                        .getOrThrow(WorldPresets.FLAT).value().createWorldDimensions(), new TitleScreen());
    }

    private void client(Minecraft mc) {
        if (ended) return;
        try {
            if (result == null) {
                check(System.nanoTime() - started < 180_000_000_000L, "client timeout");
                if (world == null) {
                    if (ProbeApi.screen(mc) instanceof TitleScreen && !ProbeApi.hasOverlay(mc) && mc.isGameLoadFinished())
                        create(mc);
                    return;
                }
                if (mc.player == null || mc.player.tickCount < 10 || ProbeApi.screen(mc) != null) return;
                var local = mc.getSingleplayerServer();
                check(marked() && local != null && !local.isPublished() && mc.getConnection() != null
                        && mc.getConnection().getConnection().isMemoryConnection() && (target == null || target == local),
                        "unexpected connection");
                if (target == null) target = local;
                if (renamedPanel != null) {
                    checkButtons(mc);
                    renamedPanel = null;
                    mc.getConnection().sendCommand("minebot bot resetname Atlas!");
                }
                if (outbound == null) return;
                replies = "";
                mc.getConnection().sendCommand("minebot " + outbound);
                outbound = null;
                return;
            }
        } catch (Exception failure) {
            result = failure.toString();
        }
        ended = true;
        if (target != null && mc.getSingleplayerServer() == target && mc.level != null)
            mc.disconnectFromWorld(ClientLevel.DEFAULT_QUIT_MESSAGE);
        System.out.println(result.isEmpty() ? "SURVIVAL_PROBE_PASS survival" + (damage ? " damage=true" : "")
                : "SURVIVAL_PROBE_FAIL survival " + result);
        mc.stop();
    }

    private void server(MinecraftServer server) {
        if (server != target || result != null) return;
        try {
            check(server.isSameThread() && server.isSingleplayer() && !server.isPublished() && marked()
                    && server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize().equals(world)
                    && world.toRealPath().equals(root.toRealPath().resolve("saves").resolve(NAME))
                    && server.overworld().isFlat() && server.getWorldData().isAllowCommands() == cheats,
                    "unexpected integrated world");
            var players = server.getPlayerList();
            if (host == null) {
                check(players.getPlayers().size() == 1, "unexpected initial roster");
                host = players.getPlayers().getFirst();
                check(server.isSingleplayerOwner(host.nameAndId()), "expected local owner");
                ProbeApi.rules(server).set(GameRules.SPAWN_MOBS, false, server);
                if (damage) {
                    command("bot join MineBot");
                    until("companion joined", () -> bot != null && bot.tickCount >= 5);
                    command("bot rename MineBot Nova", "Companion name set to Nova.");
                    then("prepare damage course", this::damageCourse);
                } else {
                    // Capture immutable snapshots in one callback, before the loader can win a tick race.
                    idlePanel = snapshot();
                    host.connection.handleChatCommand(new ServerboundChatCommandPacket("minebot bot join MineBot"));
                    preparingPanel = snapshot();
                    Class.forName(PANEL).getMethod("emergency", ServerPlayer.class).invoke(null, host);
                    until("preparation cancelled", () -> replies.contains("Companion request cancelled."));
                    command("bot join MineBot");
                    until("companion joined", () -> bot != null && bot.tickCount >= 5);
                    command("bot rename MineBot Atlas!", "Companion name set to Atlas!");
                    then("check panel controls", () -> renamedPanel = snapshot());
                    until("name restored", () -> replies.contains("Companion name set to MineBot."));
                    then("set up course", this::setup);
                }
            }
            check(players.getPlayer(host.getUUID()) == host && host.level() == server.overworld()
                    && host.gameMode() == GameType.SURVIVAL && players.isOp(host.nameAndId()) == cheats,
                    "unexpected host permissions");
            check(visitor == null ? players.getPlayers().size() <= 2 :
                    players.getPlayers().size() == 3 && players.getPlayer(visitor.getUUID()) == visitor
                    && visitor.connection.isAcceptingMessages(), "unexpected player");
            if (bot == null && players.getPlayers().size() == 2)
                bot = players.getPlayers().stream().filter(p -> p != host).findFirst().orElseThrow();
            if (bot != null) check(players.getPlayer(bot.getUUID()) == bot && bot.level() == server.overworld()
                    && bot.getUUID().version() == 8 && bot.gameMode() == GameType.SURVIVAL
                    && !players.isOp(bot.nameAndId()) && !bot.permissions().hasPermission(Permissions.COMMANDS_MODERATOR),
                    "companion changed or privileged");

            Step step = steps.getFirst();
            check(++age <= 350, "timeout " + replies);
            if (outbound != null || !step.ready.getAsBoolean()) return;
            log("tick=" + server.getTickCount() + " " + step.label);
            step.action.run();
            steps.removeFirst();
            age = 0;
            if (steps.isEmpty()) result = "";
        } catch (Exception failure) {
            result = (steps.isEmpty() ? "setup" : steps.getFirst().label) + " " + failure;
        }
    }

    private void then(String label, Action action) {
        steps.add(new Step(label, () -> true, action));
    }

    private void until(String label, java.util.function.BooleanSupplier condition) {
        steps.add(new Step(label, condition, () -> {}));
    }

    private void command(String tail, String... receipts) {
        then("/minebot " + tail, () -> outbound = tail);
        for (String receipt : receipts) until("received " + receipt, () -> replies.contains(receipt));
    }

    private Object snapshot() throws ReflectiveOperationException {
        Object panel = Class.forName(PANEL).getMethod("snapshot", ServerPlayer.class).invoke(null, host);
        check(panel != null, "missing local owner panel");
        return panel;
    }

    private String work() throws ReflectiveOperationException {
        return LanFixture.work(host);
    }

    // The probe has no compile-time dependency on MineBot. Build native widgets on the client thread.
    private static Screen home(Minecraft mc, Object state) throws ReflectiveOperationException {
        var type = Class.forName("dev.minebot.client.MineBotScreen");
        var constructor = type.getDeclaredConstructor(ClientPacketListener.class, Screen.class);
        constructor.setAccessible(true);
        var screen = (Screen) constructor.newInstance(mc.getConnection(), null);
        var populate = type.getDeclaredMethod("populate", state.getClass());
        populate.setAccessible(true);
        populate.invoke(screen, state);
        return screen;
    }

    private static boolean enabled(Screen page, String key) {
        var label = Component.translatable("minebot." + key).getString();
        for (var child : page.children())
            if (child instanceof Button b && b.getMessage().getString().equals(label)) return ProbeWidget.visible(b) && b.active;
        throw new IllegalStateException("missing button " + key + " among " + page.children().stream()
                .filter(Button.class::isInstance).map(b -> ((Button) b).getMessage().getString()).toList());
    }

    private void checkButtons(Minecraft mc) throws ReflectiveOperationException {
        boolean idle = enabled(home(mc, idlePanel), "stop_all");
        boolean preparing = enabled(home(mc, preparingPanel), "stop_all");
        var renamed = home(mc, renamedPanel);
        var actions = renamed.children().stream().filter(Button.class::isInstance).count();
        log("Stop everyone idle=" + idle + " preparing=" + preparing + " Atlas! controls=" + actions);
        check(!idle && preparing && actions == 5 && enabled(renamed, "help") && enabled(renamed, "stop_all"),
                "unexpected panel controls");
    }

    private void area(String action) {
        String setting = action.equals("revoke") ? "off" : action;
        command("config work " + setting, switch (setting) {
            case "preview" -> "Preview · ";
            case "confirm" -> "Active · ";
            default -> "Work area closed.";
        });
        then("area " + setting, () -> {
            String status = work();
            log("area " + status);
            if (setting.equals("off")) check(status.equals("Off"), "area still active");
            else check(status.startsWith(setting.equals("preview") ? "Preview · " : "Active · ")
                    && status.contains("minecraft:overworld (" + start.below().toShortString() + ")")
                    && status.endsWith("MineBot"), "unexpected area " + status);
        });
    }

    private void setup() throws ReflectiveOperationException {
        check(work().equals("Off"), "area must default to Off");
        check(bot.getInventory().isEmpty() && host.getInventory().isEmpty(), "expected empty inventories");
        start = host.blockPosition().above(10);
        ore = start.east(2).south(3);
        lip = start.below().east(4).north();
        var level = host.level();
        for (int x = -3; x <= 4; x++)
            for (int z = -3; z <= 6; z++)
                level.setBlockAndUpdate(start.offset(x, -1, z), Blocks.STONE.defaultBlockState());
        for (var p : List.of(ore, ore.west(), ore.east()))
            level.setBlockAndUpdate(p, Blocks.IRON_ORE.defaultBlockState());
        standBot(start.east(2));
        moveHost(Vec3.atBottomCenterOf(start));
        aim(ore);
        command("attack MineBot", "/minebot help");
        command("command mine MineBot iron 2", DENIED);
        area("preview");
        command("command mine MineBot iron 2", DENIED);
        area("confirm");
        sameTickModeChange();
        mineAndDeliver();
        bridge();
    }

    private void standBot(BlockPos feet) {
        bot.snapTo(Vec3.atBottomCenterOf(feet), 0, 0);
        bot.setDeltaMovement(Vec3.ZERO);
        bot.setOnGround(true);
    }

    // A normal server-side player with a socket-free connection, as in LanFixture.
    private static final class VisitorLink extends Connection {
        final EmbeddedChannel channel = new EmbeddedChannel(this);
        final StringBuilder inbox = new StringBuilder();
        private PacketListener listener;

        VisitorLink() { super(PacketFlow.SERVERBOUND); }
        @Override public <T extends PacketListener> void setupInboundProtocol(ProtocolInfo<T> info, T listener) {
            this.listener = listener;
        }
        @Override public PacketListener getPacketListener() { return listener; }
        @Override public void send(Packet<?> packet, ChannelFutureListener callback, boolean flush) {
            if (packet instanceof ClientboundSystemChatPacket chat) inbox.append(chat.content().getString()).append('\n');
        }
    }

    private static void hit(ServerPlayer player, int points) {
        float before = player.getHealth();
        check(player.hurtServer(player.level(), player.damageSources().generic(), points)
                && player.getHealth() == before - points, "damage did not land on " + player.nameAndId().name()
                + " at " + player.position() + " ticks=" + player.tickCount + " HP " + before + " -> " + player.getHealth());
    }

    private void standVisitor(BlockPos feet) {
        var level = visitor.level();
        check(level.getBlockState(feet.below()).isFaceSturdy(level, feet.below(), Direction.UP)
                && level.isEmptyBlock(feet) && level.isEmptyBlock(feet.above()), "invalid visitor ground " + feet);
        visitor.snapTo(Vec3.atBottomCenterOf(feet), 0, 0);
        visitor.setDeltaMovement(Vec3.ZERO);
        visitor.setOnGround(true);
    }

    private void damageCourse() {
        check(host.getInventory().isEmpty() && bot.getInventory().isEmpty(), "expected empty inventories");
        var profile = new GameProfile(UUID.randomUUID(), "Visitor");
        var link = new VisitorLink();
        visitor = new ServerPlayer(target, host.level(), profile, ClientInformation.createDefault());
        start = host.blockPosition();
        standVisitor(start.south(3));
        target.getPlayerList().placeNewPlayer(link, visitor, CommonListenerCookie.createInitial(profile, false));
        visitor.connection.handleAcceptPlayerLoad(new ServerboundPlayerLoadedPacket());
        standVisitor(start.south(3));
        standBot(start.east(2));
        for (var player : List.of(host, visitor, bot)) player.getFoodData().setFoodLevel(14);
        bot.getInventory().setItem(14, new ItemStack(Items.STONE, 7));
        var original = bot.connection;
        until("wait out spawn immunity", () -> {
            // The embedded visitor has no network tick or incoming movement packets.
            visitor.doTick();
            return age >= 80;
        });
        then("verify stationary fixtures", () -> {
            log("host=" + host.position() + " bot=" + bot.position() + " visitor=" + visitor.position()
                    + " visitor ticks=" + visitor.tickCount);
            check(host.blockPosition().equals(start) && bot.blockPosition().equals(start.east(2))
                    && visitor.blockPosition().equals(start.south(3)), "unexpected spawn movement");
        });
        then("/minebot command follow Nova", () -> outbound = "command follow Nova");
        until("following", () -> replies.contains("running follow"));
        then("visible bystander hit", () -> {
            check(visitor.distanceToSqr(bot) <= 36 && bot.hasLineOfSight(visitor), "visitor out of sight");
            link.inbox.setLength(0);
            replies = "";
            hit(visitor, 1);
        });
        until("separate bystander hit", () -> age >= 65);
        for (int i = 1; i <= 5; i++) {
            if (i > 1) until("space hits", () -> age >= 89);
            then("owner hit " + i, () -> hit(host, 1));
        }
        until("drain human injury messages", () -> age >= 20);
        then("five hits, zero notifications", () -> {
            check(replies.isBlank() && link.inbox.isEmpty(), "human damage broadcast owner=" + replies
                    + " visitor=" + link.inbox);
            check(host.getHealth() == 15 && visitor.getHealth() == 19 && bot.getHealth() == 20, "damage crossed players");
            moveHost(Vec3.atBottomCenterOf(start.east(10)));
        });
        until("follow without reissuing", () -> {
            check(age <= 160, "no approach host=" + host.position() + " bot=" + bot.position());
            return host.blockPosition().equals(start.east(10)) && bot.distanceToSqr(host) < 25 && bot.onGround();
        });
        then("/minebot bot status Nova", () -> {
            check(replies.isBlank(), "late human damage message " + replies);
            standVisitor(bot.blockPosition().south(3));
            outbound = "bot status Nova";
        });
        until("continuous follow", () -> replies.contains("Following") && replies.contains("HP 20/20"));
        then("Nova hurt", () -> {
            check(visitor.distanceToSqr(bot) <= 36 && bot.hasLineOfSight(visitor), "visitor lost sight");
            replies = "";
            hit(bot, 6);
        });
        until("first personal notice", () -> age >= 20);
        then("repeat ordinary injury", () -> {
            checkNotices(14);
            hit(bot, 1);
        });
        until("within same 60-tick window", () -> age >= 20);
        then("low health escalation", () -> {
            checkNotices(14);
            hit(bot, 7);
        });
        until("immediate low health", () -> age >= 10);
        then("one escalation", () -> checkNotices(14, 6));
        until("past debounce window", () -> age >= 65);
        then("no duplicate or public notice", () -> {
            checkNotices(14, 6);
            check(link.inbox.isEmpty(), "private notice leaked to visitor " + link.inbox);
            check(bot.connection == original && bot.getHealth() == 6 && host.getHealth() == 15
                    && visitor.getHealth() == 19 && bot.getFoodData().getFoodLevel() == 14
                    && bot.getInventory().getItem(14).is(Items.STONE) && bot.getInventory().countItem(Items.STONE) == 7
                    && host.getInventory().isEmpty() && visitor.getInventory().isEmpty(), "unexpected player state");
            visitor.connection.onDisconnect(new DisconnectionDetails(Component.literal("Visitor left")));
            link.channel.finishAndReleaseAll();
            visitor = null;
        });
    }

    private void checkNotices(int... health) {
        var lines = replies.lines().filter(s -> !s.isBlank()).toList();
        check(lines.size() == health.length, "incorrect notification count " + lines);
        for (int i = 0; i < health.length; i++)
            check(lines.get(i).contains("Nova") && lines.get(i).contains("HP " + health[i] + "/20")
                    && !lines.get(i).contains("MB-"), "wrong injury notice " + lines);
    }

    private void moveHost(Vec3 feet) {
        host.teleportTo(feet.x(), feet.y(), feet.z());
    }

    private void aim(BlockPos pos) {
        then("look at " + pos, () -> host.lookAt(EntityAnchorArgument.Anchor.EYES,
                pos.equals(lip) ? Vec3.atBottomCenterOf(lip.above()) : Vec3.atCenterOf(pos)));
        until("check owner ray", () -> age >= 5 && host.onGround()
                && host.pick(4.5, 1, true) instanceof BlockHitResult hit
                && hit.getType() == HitResult.Type.BLOCK && hit.getBlockPos().equals(pos));
    }

    private void sameTickModeChange() {
        UUID original = bot.getUUID();
        then("enable session model without making a request", () -> Class.forName(PANEL)
                .getMethod("enable", ServerPlayer.class, String.class, String.class, String.class, int.class)
                .invoke(null, host, "https://127.0.0.1/v1/chat/completions", "test", "dummy", 1));
        until("model ready", () -> replies.contains("Model enabled for this session."));
        then("retire grants on same-tick mode change", () -> {
            check(work().startsWith("Active · "), "expected active work area");
            // Hold a real ticket at the plan admission boundary without contacting a provider.
            Object manager = ((Optional<?>) Class.forName("dev.minebot.MineBot")
                    .getMethod("sessions", MinecraftServer.class).invoke(null, target)).orElseThrow();
            Object registry = manager.getClass().getMethod("registry").invoke(manager);
            Object id = ((List<?>) registry.getClass().getMethod("resolve", UUID.class, String.class)
                    .invoke(registry, host.getUUID(), "MineBot")).getFirst();
            Object slot = ((Optional<?>) manager.getClass().getMethod("task", id.getClass())
                    .invoke(manager, id)).orElseThrow();
            Object ticket = slot.getClass().getMethod("begin", UUID.class).invoke(slot, UUID.randomUUID());
            host.setGameMode(GameType.CREATIVE);
            check(host.gameMode() == GameType.CREATIVE, "mode change rejected");
            host.setGameMode(GameType.SURVIVAL);
            check(host.gameMode() == GameType.SURVIVAL, "survival restore rejected");
            Object panel = snapshot();
            String model = (String) panel.getClass().getMethod("model").invoke(panel);
            check(work().equals("Off") && model.startsWith("Off"), "retained grants " + work() + " / " + model);
            Object follow = Class.forName("dev.minebot.task.Step").getConstructor(String.class, String.class, int.class)
                    .newInstance("follow", "owner", 0);
            check(!(boolean) slot.getClass().getMethod("accept", ticket.getClass(), List.class)
                    .invoke(slot, ticket, List.of(follow)), "late model plan accepted");
            check(target.getPlayerList().getPlayer(original) == null, "old companion still present");
            bot = null;
        });
        until("no automatic return", () -> age >= 5 && bot == null);
        command("bot join MineBot");
        until("original companion rejoined", () -> bot != null && bot.tickCount >= 5 && bot.getUUID().equals(original));
        aim(ore);
        area("preview");
        area("confirm");
        command("command resume MineBot", "No task is paused for supplies.");
    }

    private void mineAndDeliver() {
        command("command mine MineBot iron 2", "Mining up to 2 iron ore.", "stone pickaxe or better");
        command("command resume MineBot", "stone pickaxe or better");
        then("supply one pickaxe", () -> bot.getInventory().setItem(14, new ItemStack(Items.STONE_PICKAXE)));
        until("supplied, awaiting explicit resume", () -> replies.contains("Ready. Use /minebot command resume MineBot."));
        then("no automatic mining", () -> check(breaks == 0 && bot.getInventory().getItem(14).getDamageValue() == 0,
                "mined before resume"));
        command("command resume MineBot", "Mining finished. Mined 2 of 2. Collected 2 items.");
        then("verify two survival breaks and two pickups", () -> {
            check(breaks == 2 && bot.getMainHandItem().is(Items.STONE_PICKAXE)
                    && bot.getMainHandItem().getDamageValue() == 2
                    && host.level().getBlockState(ore).isAir() && host.level().getBlockState(ore.west()).isAir()
                    && host.level().getBlockState(ore.east()).is(Blocks.IRON_ORE)
                    && bot.getInventory().countItem(Items.RAW_IRON) == 2
                    && host.getInventory().countItem(Items.RAW_IRON) == 0, "incorrect harvest");
            moveHost(bot.position().add(-2.25, 0, 0));
        });
        until("safe handoff range", () -> age >= 5 && host.onGround() && host.distanceToSqr(bot) < 10);
        command("command deliver MineBot", "Tossed 2 items.");
        then("verify real throw", () -> {
            var items = ironDrops();
            check(items.size() == 1 && items.getFirst().getItem().getCount() == 2
                    && bot.getInventory().countItem(Items.RAW_IRON) == 0, "incorrect handoff");
        });
        // Wait until the throw has landed, then walk the fixture owner onto any uncollected stack.
        until("wait for landing", () -> ironDrops().isEmpty() || ironDrops().getFirst().onGround());
        then("collect at landing", () -> {
            var items = ironDrops();
            if (!items.isEmpty()) moveHost(items.getFirst().position());
        });
        until("owner picked up two raw iron", () -> host.getInventory().countItem(Items.RAW_IRON) == 2
                && ironDrops().isEmpty());
        command("command deliver MineBot", "No verified mining drops to deliver.");
    }

    private List<ItemEntity> ironDrops() {
        return host.level().getEntitiesOfClass(ItemEntity.class, new AABB(start).inflate(12),
                entity -> entity.getItem().is(Items.RAW_IRON));
    }

    private void bridge() {
        then("prepare short bridge", () -> {
            standBot(lip.above());
            moveHost(Vec3.atBottomCenterOf(lip.above()).add(-2.25, 0, 0));
            bot.getInventory().setItem(14, new ItemStack(Items.COBBLESTONE, 2));
        });
        aim(lip);
        area("revoke");
        command("command confirm MineBot", NO_PREVIEW);
        command("command bridge MineBot 3", DENIED);
        regrant();
        command("command bridge MineBot 3", "Paused for cobblestone.");
        command("command resume MineBot", "I need 1 more cobblestone.");
        // Resume must be the first companion order after revoking a supply pause.
        area("revoke");
        regrant();
        command("command resume MineBot", "No task is paused for supplies.");
        command("command bridge MineBot 3", "Paused for cobblestone.");
        then("supply last stone", () -> bot.getInventory().setItem(15, new ItemStack(Items.COBBLESTONE)));
        until("bridge refill ready", () -> replies.contains("Ready. Use /minebot command resume MineBot."));
        command("command confirm MineBot", NO_PREVIEW);
        String span = "Bridge east from (" + lip.east().toShortString() + ") to (" + lip.east(3).toShortString()
                + "), 3 cobblestone. Use /minebot command confirm MineBot";
        command("command resume MineBot", span);
        command("bot status MineBot", "Awaiting confirmation", "Bridge 0/3");
        area("revoke");
        // No intervening order may clear a stale preview on behalf of the area revocation.
        regrant();
        command("command confirm MineBot", NO_PREVIEW);
        command("command bridge MineBot 3", span);
        command("command stop MineBot", "stopped");
        command("command confirm MineBot", NO_PREVIEW);
        command("command bridge MineBot 3", span);
        until("hold preview", () -> age >= 15);
        then("verify untouched span", () -> verifySpan(0));
        command("command confirm MineBot", "Bridge confirmed.", "Bridge complete. Placed 3 of 3.");
        then("verify three actual uses and consumption", () -> verifySpan(3));
        area("revoke");
    }

    private void regrant() {
        then("return to original center", () -> moveHost(Vec3.atBottomCenterOf(start)));
        until("centered", () -> age >= 5 && host.blockPosition().equals(start));
        area("preview");
        area("confirm");
        then("return to lip", () -> moveHost(Vec3.atBottomCenterOf(lip.above()).add(-2.25, 0, 0)));
        aim(lip);
    }

    private void verifySpan(int count) {
        check(uses == count && bot.getInventory().countItem(Items.COBBLESTONE) == 3 - count
                && bot.onGround() && bot.getY() == lip.getY() + 1 && breaks == 2
                && host.getInventory().countItem(Items.RAW_IRON) == 2, "incorrect inventory or use count " + uses);
        for (int i = 1; i <= 4; i++) {
            var state = host.level().getBlockState(lip.east(i));
            check(i <= count ? state.is(Blocks.COBBLESTONE) : state.isAir(), "unexpected span cell " + i);
        }
    }
}
