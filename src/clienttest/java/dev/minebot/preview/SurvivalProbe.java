package dev.minebot.preview;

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
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.world.Difficulty;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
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
    private String preview;

    @Override
    public void onInitializeClient() {
        if (!"survival".equals(System.getProperty("minebot.probe"))) return;
        root = FabricLoader.getInstance().getGameDir().toAbsolutePath().normalize();
        if (!marked()) return;
        started = System.nanoTime();
        ClientTickEvents.END_CLIENT_TICK.register(this::client);
        ClientReceiveMessageEvents.GAME.register((message, overlay) -> {
            if (target == null || overlay) return;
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
        var settings = new LevelSettings(NAME, GameType.SURVIVAL,
                new LevelSettings.DifficultySettings(Difficulty.NORMAL, false, false),
                cheats, WorldDataConfiguration.DEFAULT);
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
                    if (mc.gui.screen() instanceof TitleScreen && mc.gui.overlay() == null && mc.isGameLoadFinished())
                        create(mc);
                    return;
                }
                if (mc.player == null || mc.player.tickCount < 10 || mc.gui.screen() != null) return;
                var local = mc.getSingleplayerServer();
                check(marked() && local != null && !local.isPublished() && mc.getConnection() != null
                        && mc.getConnection().getConnection().isMemoryConnection() && (target == null || target == local),
                        "unexpected connection");
                if (target == null) target = local;
                if (renamedPanel != null) {
                    checkButtons(mc);
                    renamedPanel = null;
                    mc.getConnection().sendCommand("ai Atlas! {resetname}");
                }
                if (outbound == null) return;
                replies = "";
                mc.getConnection().sendCommand("ai MineBot {" + outbound + "}");
                outbound = null;
                return;
            }
        } catch (Exception failure) {
            result = failure.toString();
        }
        ended = true;
        if (target != null && mc.getSingleplayerServer() == target && mc.level != null)
            mc.disconnectFromWorld(ClientLevel.DEFAULT_QUIT_MESSAGE);
        System.out.println(result.isEmpty() ? "SURVIVAL_PROBE_PASS survival" : "SURVIVAL_PROBE_FAIL survival " + result);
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
                server.getGameRules().set(GameRules.SPAWN_MOBS, false, server);
                // Capture immutable snapshots in one callback, before the loader can win a tick race.
                idlePanel = snapshot();
                Class.forName("dev.minebot.MineBot").getMethod("handleLocal", ServerPlayer.class, String.class)
                        .invoke(null, host, "MineBot {join}");
                preparingPanel = snapshot();
                Class.forName(PANEL).getMethod("act", ServerPlayer.class, String.class, int.class, String.class)
                        .invoke(null, host, "stop", -1, "");
                until("preparation cancelled", () -> replies.contains("Companion join cancelled."));
                command("join");
                until("companion joined", () -> bot != null && bot.tickCount >= 5);
                command("rename Atlas!", "Companion name set to Atlas!");
                then("check panel controls", () -> renamedPanel = snapshot());
                until("name restored", () -> replies.contains("Companion name set to MineBot."));
                then("set up course", this::setup);
            }
            check(players.getPlayer(host.getUUID()) == host && host.level() == server.overworld()
                    && host.gameMode() == GameType.SURVIVAL && players.isOp(host.nameAndId()) == cheats,
                    "unexpected host permissions");
            check(players.getPlayers().size() <= 2, "unexpected player");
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

    private void command(String order, String... receipts) {
        then("/ai MineBot {" + order + "}", () -> outbound = order);
        for (String receipt : receipts) until("received " + receipt, () -> replies.contains(receipt));
    }

    private Object snapshot() throws ReflectiveOperationException {
        Object panel = Class.forName(PANEL).getMethod("snapshot", ServerPlayer.class).invoke(null, host);
        check(panel != null, "missing local owner panel");
        return panel;
    }

    private String work() throws ReflectiveOperationException {
        Object panel = snapshot();
        return (String) panel.getClass().getMethod("work").invoke(panel);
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
            if (child instanceof Button b && b.getMessage().getString().equals(label)) return b.isVisible() && b.active;
        throw new IllegalStateException("missing button " + key + " among " + page.children().stream()
                .filter(Button.class::isInstance).map(b -> ((Button) b).getMessage().getString()).toList());
    }

    private void checkButtons(Minecraft mc) throws ReflectiveOperationException {
        boolean idle = enabled(home(mc, idlePanel), "stop_all");
        boolean preparing = enabled(home(mc, preparingPanel), "stop_all");
        var renamed = home(mc, renamedPanel);
        var actions = List.of("leave", "status", "follow", "wait").stream()
                .filter(key -> enabled(renamed, key)).toList();
        log("Stop everyone idle=" + idle + " preparing=" + preparing + " Atlas! orders=" + actions);
        check(!idle && preparing && actions.isEmpty() && enabled(renamed, "stop") && enabled(renamed, "stop_all"),
                "unexpected panel controls");
    }

    private void area(String action) {
        then("area " + action, () -> {
            Class.forName(PANEL).getMethod("act", ServerPlayer.class, String.class, int.class, String.class)
                    .invoke(null, host, action, 0, action.equals("confirm") ? preview : "");
            String status = work();
            log("area " + status);
            if (action.equals("revoke")) {
                check(status.equals("Off"), "area still active");
            } else {
                if (action.equals("preview")) preview = status;
                check(status.startsWith(action.equals("preview") ? "Preview · " : "Active · ")
                        && status.contains("minecraft:overworld (" + start.below().toShortString() + ")")
                        && status.endsWith("MineBot"), "unexpected area " + status);
            }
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
        command("attack", "I cannot attack players or creatures.");
        command("mine iron 2", DENIED);
        area("preview");
        command("mine iron 2", DENIED);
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
            check(work().equals("Off") && model.equals("Off"), "retained grants " + work() + " / " + model);
            Object follow = Class.forName("dev.minebot.task.Step").getConstructor(String.class, String.class, int.class)
                    .newInstance("follow", "owner", 0);
            check(!(boolean) slot.getClass().getMethod("accept", ticket.getClass(), List.class)
                    .invoke(slot, ticket, List.of(follow)), "late model plan accepted");
            check(target.getPlayerList().getPlayer(original) == null, "old companion still present");
            bot = null;
        });
        until("no automatic return", () -> age >= 5 && bot == null);
        command("join");
        until("original companion rejoined", () -> bot != null && bot.tickCount >= 5 && bot.getUUID().equals(original));
        aim(ore);
        area("preview");
        area("confirm");
        command("resume", "No task is paused for supplies.");
    }

    private void mineAndDeliver() {
        command("mine iron 2", "Mining up to 2 iron ore.", "stone pickaxe or better");
        command("resume", "stone pickaxe or better");
        then("supply one pickaxe", () -> bot.getInventory().setItem(14, new ItemStack(Items.STONE_PICKAXE)));
        until("supplied, awaiting explicit resume", () -> replies.contains("Ready. Use /ai MineBot {resume}."));
        then("no automatic mining", () -> check(breaks == 0 && bot.getInventory().getItem(14).getDamageValue() == 0,
                "mined before resume"));
        command("resume", "Mining finished. Mined 2 of 2. Collected 2 items.");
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
        command("deliver", "Tossed 2 items.");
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
        command("deliver", "No verified mining drops to deliver.");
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
        command("confirm", NO_PREVIEW);
        command("bridge 3", DENIED);
        regrant();
        command("bridge 3", "Paused for cobblestone.");
        command("resume", "I need 1 more cobblestone.");
        // Resume must be the first companion order after revoking a supply pause.
        area("revoke");
        regrant();
        command("resume", "No task is paused for supplies.");
        command("bridge 3", "Paused for cobblestone.");
        then("supply last stone", () -> bot.getInventory().setItem(15, new ItemStack(Items.COBBLESTONE)));
        until("bridge refill ready", () -> replies.contains("Ready. Use /ai MineBot {resume}."));
        command("confirm", NO_PREVIEW);
        String span = "Bridge east from (" + lip.east().toShortString() + ") to (" + lip.east(3).toShortString()
                + "), 3 cobblestone. Use /ai MineBot {confirm}";
        command("resume", span);
        command("status", "Awaiting confirmation", "Bridge 0/3");
        area("revoke");
        // No intervening order may clear a stale preview on behalf of the area revocation.
        regrant();
        command("confirm", NO_PREVIEW);
        command("bridge 3", span);
        command("stop", "stopped");
        command("confirm", NO_PREVIEW);
        command("bridge 3", span);
        until("hold preview", () -> age >= 15);
        then("verify untouched span", () -> verifySpan(0));
        command("confirm", "Bridge confirmed.", "Bridge complete. Placed 3 of 3.");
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
