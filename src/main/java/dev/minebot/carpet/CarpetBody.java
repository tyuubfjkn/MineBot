package dev.minebot.carpet;

import dev.minebot.bot.CompanionModes;

import carpet.patches.EntityPlayerMPFake;
import carpet.patches.FakeClientConnection;
import dev.minebot.MineBot;
import dev.minebot.bot.BotId;
import dev.minebot.bot.BotRegistry;
import dev.minebot.bot.BotRegistry.Binding;
import dev.minebot.bot.SurvivalRestore;
import dev.minebot.bot.RespawnCoordinator.Retry;
import dev.minebot.compat.BedSpawn;
import dev.minebot.compat.WorldApi;
import dev.minebot.display.CompanionName;
import dev.minebot.skin.ProfileTextures;
import dev.minebot.skin.SkinService;
import dev.minebot.world.WorldWatch;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import net.minecraft.core.BlockPos;
import net.minecraft.network.Connection;
import net.minecraft.network.DisconnectionDetails;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.game.ServerboundPlayerLoadedPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.server.permissions.PermissionLevel;
import net.minecraft.server.players.NameAndId;
import net.minecraft.world.entity.player.PlayerModelPart;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.RespawnAnchorBlock;
import net.minecraft.world.level.block.HorizontalDirectionalBlock;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/** One admission attempt. Only this instance may remove the exact body it placed. */
public final class CarpetBody {
    private static final Pattern NAMESPACE = Pattern.compile("MB-[A-Za-z0-9_]{1,13}", Pattern.CASE_INSENSITIVE);
    private static final ScopedValue<CarpetBody> RESPAWNING = ScopedValue.newInstance();
    private static final ScopedValue<Restoring> RESTORING = ScopedValue.newInstance();
    private record Restoring(ServerPlayer player, boolean keep) {}
    private record Chunk(ServerLevel level, int x, int z) {
        ChunkPos pos() { return new ChunkPos(x, z); }
    }
    record Chunks(int minX, int maxX, int minZ, int maxZ) {
        // Match WorldWatch.loaded exactly, including fractional positions crossing a block boundary.
        static Chunks collision(AABB box) {
            return new Chunks(((int) Math.floor(box.minX) - 1) >> 4, ((int) Math.floor(box.maxX) + 1) >> 4,
                    ((int) Math.floor(box.minZ) - 1) >> 4, ((int) Math.floor(box.maxZ) + 1) >> 4);
        }
    }
    private record Anchor(ServerLevel level, BlockPos pos, int charges) {}
    private static final class Waiting extends RuntimeException {
        final boolean landing;
        Waiting(String reason) { this(reason, false); }
        Waiting(String reason, boolean landing) {
            super(reason, null, false, false);
            this.landing = landing;
        }
    }

    private final CompletableFuture<ServerPlayer> result = new CompletableFuture<>();
    private final Set<Chunk> requested = new HashSet<>();
    private final TicketType ticket = new TicketType(100, TicketType.FLAG_LOADING | TicketType.FLAG_KEEP_DIMENSION_ACTIVE);
    private CompletableFuture<Vec3> shared;
    private ServerLevel sharedLevel;
    private BlockPos sharedPos;
    private Anchor intent;
    private CompletableFuture<Void> receipt;
    private boolean charged;
    private EntityPlayerMPFake candidate;
    private String obstructed;
    private String waitingReason;
    private ServerPlayer.RespawnConfig selected;
    private CompletableFuture<Boolean> admission;
    private EntityPlayerMPFake original;
    private SkinService skins;
    private boolean returning;
    private boolean respawn;
    private boolean placing;
    private long started;
    private int ticks;
    private final MinecraftServer server;
    private final Binding binding;
    private final SurvivalRestore restore;
    private final BooleanSupplier current;
    private final Supplier<String> displayName;
    private EntityPlayerMPFake placed;
    private static final String SAVE_FAILURE = "Cannot verify saved data. Preserve the player save and check the matching world backup.";
    private String refusal = "Join failed. Check the companion's status before retrying.";

    public CarpetBody(MinecraftServer server, Binding binding, SurvivalRestore restore, BooleanSupplier current,
                      Supplier<String> displayName) {
        this.server = server;
        this.binding = binding;
        this.restore = restore;
        this.current = current;
        this.displayName = displayName;
    }

    public static boolean reserved(String name) { return NAMESPACE.matcher(name).matches(); }

    public static boolean fake(ServerPlayer player) { return player instanceof EntityPlayerMPFake; }

    public static boolean fakeConnection(Connection connection) { return connection instanceof FakeClientConnection; }

    public static boolean matches(ServerPlayer player, Binding binding) {
        return fake(player) && binding.body().equals(player.getUUID())
                && player.nameAndId().equals(new NameAndId(binding.body(), binding.name()));
    }

    public CompletionStage<ServerPlayer> spawn(BotId id, SkinService skins) {
        this.skins = skins;
        var verified = CompletableFuture.completedFuture(id).thenCompose(skins::restore);
        admission = restore.admission();
        admission.thenCombine(verified, (loaded, ignored) -> loaded).whenCompleteAsync((loaded, failure) -> {
            if (result.isDone()) return;
            if (failure != null) {
                if (admission.isCompletedExceptionally()) refusal = SAVE_FAILURE;
                result.completeExceptionally(failure);
                return;
            }
            if (!binding.id().equals(id)) {
                result.completeExceptionally(new IllegalStateException("Wrong companion"));
                return;
            }
            started = System.nanoTime();
            returning = loaded;
            tick();
        }, server);
        return result;
    }

    /** Run once when admission resolves, then on world ticks only while a chunk or intent is outstanding. */
    public void tick() {
        if (started == 0 || result.isDone() || placing) return;
        placing = true;
        try {
            var body = place();
            releaseTickets();
            original = null;
            result.complete(body);
        } catch (Waiting waiting) {
            waitingReason = waiting.getMessage();
            // A loaded obstruction needs just one fresh collision probe per tick. In particular, never
            // release a paid claim to re-enter the vanilla debit path when that obstruction clears.
            if (charged) {
                // The pre-debit timeout applies only to a claim we can still safely cancel.
                // Renew a missing chunk's 100-tick ticket before expiry while retaining this candidate.
                ticks = waiting.landing ? 0 : (ticks + 1) % 80;
            } else if (waiting.landing) {
                ticks = 0;
                started = System.nanoTime();
            } else if (++ticks >= 100 || System.nanoTime() - started >= 5_000_000_000L) {
                fail(new Retry(waitingReason, terrainReady()));
            }
        } catch (RuntimeException failure) {
            fail(failure);
        } finally {
            placing = false;
        }
    }

    // Retain just the outstanding positions during a timeout, never the inventory or the abandoned body.
    private BooleanSupplier terrainReady() {
        if (requested.isEmpty()) return null;
        var chunks = Set.copyOf(requested);
        var players = server.getPlayerList();
        var ownerId = binding.owner();
        var config = selected;
        return () -> {
            var player = players.getPlayer(ownerId);
            if (player == null) return false;
            if (!Objects.equals(config, player.getRespawnConfig())) return true;
            for (var chunk : chunks) {
                if (chunk.level.getChunkSource().getChunkNow(chunk.x, chunk.z) == null) return false;
            }
            return true;
        };
    }

    private void fail(RuntimeException failure) {
        releaseTickets();
        result.completeExceptionally(failure);
    }

    /** Report the failed check without relaying paths, provider errors or internal account names. */
    public String refusal() { return refusal; }
    public String waitingReason() { return waitingReason; }

    private ServerPlayer owner() {
        var player = server.getPlayerList().getPlayer(binding.owner());
        if (player == null || fake(player) || !player.isAlive() || player.hasDisconnected()
                || !CompanionModes.ownerAllowed(player)
                || player.connection == null || player.connection.player != player
                || player.isRemoved() || BotRegistry.local(binding) && !MineBot.localOwner(player))
            throw new Retry("waiting for owner");
        return player;
    }

    private void checkIdentity(NameAndId profile) {
        var players = server.getPlayerList();
        if (!current.getAsBoolean() || placed != null || result.isDone()) throw new Retry("admission cancelled");
        if (players.getPlayer(binding.body()) != null || players.getPlayerByName(binding.name()) != null
                || server.overworld().getEntityInAnyDimension(binding.body()) != null || !ordinary(profile)
                || !returning && server.services().nameToIdCache().get(binding.body()).isPresent()) {
            refusal = "Join unavailable due to an identity conflict. Check for a player using this name.";
            throw new IllegalStateException("Identity unavailable");
        }
    }

    private ServerPlayer place() {
        var owner = owner();
        var profile = ProfileTextures.forJoin(binding, skins);
        checkIdentity(new NameAndId(profile));
        var options = companionOptions();
        if (original == null) {
            try {
                var level = returning ? restore.savedLevel(server) : campLevel(owner);
                original = EntityPlayerMPFake.respawnFake(server, level, profile, options);
                respawn = returning && restore.load(original);
            } catch (RuntimeException failure) {
                if (returning) refusal = SAVE_FAILURE;
                throw failure;
            }
        }

        var body = original;
        Anchor charge = null;
        if (!returning) {
            var camp = binding.camp();
            boolean nearby = BotRegistry.atOwner(binding);
            BlockPos pos = nearby ? WorldWatch.localCamp(owner).orElseThrow(() -> {
                refusal = "No safe ground nearby. Find open ground and retry /minebot bot join <name>.";
                return new IllegalStateException("No safe ground");
            })
                    : new BlockPos(camp.x(), camp.y(), camp.z());
            if (!nearby && !clearSpawn(body.level(), pos)) {
                refusal = "No safe ground at camp. Clear the landing and retry /minebot bot join <name>.";
                throw new IllegalStateException("Camp unavailable");
            }
            body.snapTo(Vec3.atBottomCenterOf(pos), 0, 0);
        } else if (charged) {
            // The only mutating vanilla call already ran. This branch can never run it again.
            verifyReceipt();
            if (server.isHardcore() || !Objects.equals(selected, owner.getRespawnConfig())
                    || server.getLevel(selected.respawnData().dimension()) != intent.level)
                throw new IllegalStateException("Paid spawn changed");
            requireLoaded(intent.level, intent.pos, 0);
            if (!(intent.level.getBlockState(intent.pos).getBlock() instanceof RespawnAnchorBlock)
                    || !RespawnAnchorBlock.canSetSpawn(intent.level, intent.pos))
                throw new IllegalStateException("Paid anchor unavailable");
            body = candidate;
        } else if (respawn) {
            verifyReceipt();
            var transition = preview(owner);
            charge = anchor(transition);
            if (intent != null && !intent.equals(charge)) throw new Retry("spawn point changed", () -> true);
            if (candidate == null || candidate.level() != transition.newLevel()) {
                var next = EntityPlayerMPFake.respawnFake(server, transition.newLevel(), profile, options);
                ScopedValue.where(RESTORING, new Restoring(next, restore.deathRule())).run(() -> next.restoreFrom(original, false));
                candidate = next;
            }
            if (transition.missingRespawnBlock()) candidate.setRespawnPosition(null, false);
            else candidate.copyRespawnPosition(original);
            candidate.snapTo(transition.position(), transition.yRot(), transition.xRot());
            body = candidate;
        }

        if (returning) {
            if (!inside(body.level(), body.blockPosition())) throw new Retry("spawn outside the world border");
            requireLoaded(body.level(), Chunks.collision(body.getBoundingBox()));
        }
        validate(body);
        checkIdentity(body.nameAndId());
        if (charge != null) {
            pay(charge, owner, body);
            throw new Waiting("waiting for anchor receipt");
        }
        new CompanionName(body, displayName);
        placed = body;
        restore.onJoin(body, respawn);
        server.getPlayerList().placeNewPlayer(new FakeClientConnection(PacketFlow.SERVERBOUND), body,
                WorldApi.cookie(profile, options));
        body.connection.handleAcceptPlayerLoad(new ServerboundPlayerLoadedPacket());
        if (!returning) {
            body.setOnGround(true);
            if (body.gameMode() != GameType.SURVIVAL) body.setGameMode(GameType.SURVIVAL);
        }
        return body;
    }

    private void verifyReceipt() {
        if (receipt == null) return;
        if (!receipt.isDone()) throw new Waiting("waiting for anchor receipt");
        receipt.join(); // Completed on the IO worker. Failure leaves the claim locked.
    }

    private ServerLevel campLevel(ServerPlayer owner) {
        if (BotRegistry.atOwner(binding)) return owner.level();
        for (var level : server.getAllLevels())
            if (level.dimension().identifier().toString().equals(binding.camp().dimension())) return level;
        throw new IllegalStateException("Camp dimension unavailable");
    }

    private void validate(ServerPlayer body) {
        var level = body.level();
        var pos = body.blockPosition();
        var box = body.getBoundingBox();
        for (var other : level.players()) {
            if (box.intersects(other.getBoundingBox())) {
                refusal = "The landing is occupied. Clear it and retry /minebot bot join <name>.";
                if (respawn) throw new Waiting("waiting for an unoccupied spawn", true);
                throw new Retry("spawn occupied");
            }
        }
        if (!matches(body, binding)) throw new IllegalStateException("Body identity changed");
        if (!WorldWatch.loaded(level, box) || !level.noCollision(body)) {
            refusal = "The landing is blocked or unloaded. Clear the area before retrying.";
            if (respawn) throw new Waiting("waiting for a clear spawn area", true);
            throw new Retry("waiting for a clear spawn area");
        }
        // Vanilla places a forced non-bed spawn 0.1 blocks above the specified feet position.
        if (respawn && (level.noCollision(body, box.move(0, -0.11, 0))
                || WorldWatch.hazardous(level.getBlockState(pos.below()))
                || WorldWatch.hazardous(level.getBlockState(pos))
                || WorldWatch.hazardous(level.getBlockState(pos.above()))))
            throw new Waiting("waiting for safe ground", true);
    }

    private TeleportTransition preview(ServerPlayer owner) {
        if (server.isHardcore()) throw new IllegalStateException("Hardcore death");
        obstructed = null;
        original.copyRespawnPosition(owner);
        var config = owner.getRespawnConfig();
        if (!Objects.equals(selected, config)) {
            if (intent != null) throw new Retry("owner spawn changed", () -> true);
            releaseTickets();
            selected = config;
        }
        if (config != null) {
            var point = config.respawnData();
            var level = server.getLevel(point.dimension());
            if (level != null && inside(level, point.pos())) {
                requireLoaded(level, point.pos(), 0);
                var state = level.getBlockState(point.pos());
                boolean bed = WorldApi.isBed(state.getBlock());
                if (bed) {
                    var foot = point.pos().relative(state.getValue(HorizontalDirectionalBlock.FACING).getOpposite());
                    requireLoaded(level, foot, 2);
                    if (BedSpawn.valid(level, point.pos())) obstructed = "waiting for clear ground beside your bed";
                } else if (state.getBlock() instanceof RespawnAnchorBlock
                        && (config.forced() || state.getValue(RespawnAnchorBlock.CHARGE) > 0)
                        && RespawnAnchorBlock.canSetSpawn(level, point.pos())) {
                    obstructed = "waiting for clear ground at your respawn anchor";
                }
                requireLoaded(level, point.pos(), bed || state.getBlock() instanceof RespawnAnchorBlock ? 2 : 1);
            } else original.setRespawnPosition(null, false);
        }
        var transition = ScopedValue.where(RESPAWNING, this).call(() -> WorldApi.respawn(original, false));
        if (transition.missingRespawnBlock() && obstructed != null) throw new Waiting(obstructed, true);
        if (config == null) restore.spawnReason("at world spawn (no personal spawn)");
        else if (transition.missingRespawnBlock() || original.getRespawnConfig() == null)
            restore.spawnReason("at world spawn (personal spawn invalid or anchor empty)");
        else if (config.forced()) restore.spawnReason("at your assigned spawn");
        else restore.spawnReason("beside your bed");
        return transition;
    }

    private Anchor anchor(TeleportTransition transition) {
        var config = original.getRespawnConfig();
        if (config == null || transition.missingRespawnBlock() || config.forced()) return null;
        var pos = config.respawnData().pos();
        var level = transition.newLevel();
        var state = level.getBlockState(pos);
        if (!(state.getBlock() instanceof RespawnAnchorBlock)) return null;
        return new Anchor(level, pos, state.getValue(RespawnAnchorBlock.CHARGE));
    }

    private void pay(Anchor charge, ServerPlayer owner, ServerPlayer body) {
        if (intent == null) {
            intent = charge;
            receipt = restore.anchorIntent(charge.level.dimension().identifier().toString(),
                    charge.pos.asLong(), charge.charges);
            throw new Waiting("waiting for anchor receipt");
        }
        if (!current.getAsBoolean() || owner() != owner || server.isHardcore()
                || !Objects.equals(original.getRespawnConfig(), owner.getRespawnConfig()))
            throw new Retry("owner spawn changed", () -> true);
        restore.beginPayment();
        var actual = ScopedValue.where(RESPAWNING, this).call(() -> WorldApi.respawn(original, true));
        if (actual.newLevel() != body.level() || !actual.position().equals(body.position())
                || actual.missingRespawnBlock()
                || charge.level.getBlockState(charge.pos).getValue(RespawnAnchorBlock.CHARGE) != charge.charges - 1)
            throw new IllegalStateException("Anchor result uncertain");
        charged = true;
        ticks = 0;
        receipt = restore.anchorPaid();
        restore.spawnReason("at your respawn anchor");
    }

    private boolean ordinary(NameAndId profile) {
        return !server.getPlayerList().isOp(profile) && (!BotRegistry.local(binding)
                || server.getProfilePermissions(profile).level() == PermissionLevel.ALL);
    }

    // A fake has no client to enable the skin layers after login. Set them before the initial player info.
    private static ClientInformation companionOptions() {
        var defaults = ClientInformation.createDefault();
        int layers = 0;
        for (var part : PlayerModelPart.values()) layers |= part.getMask();
        return new ClientInformation(defaults.language(), defaults.viewDistance(), defaults.chatVisibility(),
                defaults.chatColors(), layers, defaults.mainHand(), defaults.textFilteringEnabled(),
                defaults.allowsListing(), defaults.particleStatus());
    }

    public static Boolean deathRule(ServerPlayer player) {
        return RESTORING.isBound() && RESTORING.get().player == player ? RESTORING.get().keep : null;
    }

    public static BlockPos worldSpawn(ServerPlayer player, ServerLevel level, BlockPos pos) {
        if (!RESPAWNING.isBound() || RESPAWNING.get().original != player) return null;
        return RESPAWNING.get().adjusted(level, pos);
    }

    private BlockPos adjusted(ServerLevel level, BlockPos pos) {
        // Vanilla falls back for both impossible and temporarily obstructed personal spawns.
        if (obstructed != null) throw new Waiting(obstructed, true);
        if (shared == null || sharedLevel != level || !pos.equals(sharedPos)) {
            if (shared != null) shared.cancel(false);
            sharedLevel = level;
            sharedPos = pos.immutable();
            shared = WorldApi.worldSpawn(level, pos);
        }
        if (!shared.isDone()) throw new Waiting("loading world spawn");
        return BlockPos.containing(shared.join());
    }

    public static boolean clearSpawn(ServerLevel level, BlockPos pos) {
        return inside(level, pos) && level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4) != null
                && level.isEmptyBlock(pos) && level.isEmptyBlock(pos.above())
                && level.getBlockState(pos.below()).isSolidRender() && !WorldWatch.hazardous(level.getBlockState(pos.below()));
    }

    private static boolean inside(ServerLevel level, BlockPos pos) {
        return level.isInWorldBounds(pos) && level.isInWorldBounds(pos.above())
                && level.getWorldBorder().isWithinBounds(pos);
    }

    private void requireLoaded(ServerLevel level, BlockPos pos, int margin) {
        if (!inside(level, pos)) throw new Retry("spawn outside the world border");
        requireLoaded(level, new Chunks((pos.getX() - margin) >> 4, (pos.getX() + margin) >> 4,
                (pos.getZ() - margin) >> 4, (pos.getZ() + margin) >> 4));
    }

    private void requireLoaded(ServerLevel level, Chunks area) {
        var chunks = level.getChunkSource();
        boolean ready = true;
        for (int x = area.minX; x <= area.maxX; x++) {
            for (int z = area.minZ; z <= area.maxZ; z++) {
                if (chunks.getChunkNow(x, z) != null) continue;
                ready = false;
                var chunk = new Chunk(level, x, z);
                if (requested.add(chunk) || ticks == 0) chunks.addTicketAndLoadWithRadius(ticket, chunk.pos(), 0);
            }
        }
        if (!ready) throw new Waiting("loading spawn chunks");
    }

    private void releaseTickets() {
        for (var chunk : requested) chunk.level.getChunkSource().removeTicketWithRadius(ticket, chunk.pos(), 0);
        requested.clear();
        if (shared != null && !shared.isDone()) shared.cancel(false);
        shared = null;
    }

    public boolean present() {
        return placed != null && server.getPlayerList().getPlayer(binding.body()) == placed;
    }

    public boolean owns(ServerPlayer player) {
        return player != null && player == placed && present() && matches(player, binding)
                && !player.hasDisconnected() && !player.isRemoved() && CompanionModes.playable(player.gameMode())
                && ordinary(player.nameAndId());
    }

    /** Invoke the fake listener directly on the server thread, including during shutdown when queued kills may not run. */
    public void disconnect() {
        releaseTickets();
        if (placed == null && !result.isDone() && admission != null) {
            // The worker must still settle its claim. An outstanding skin check cannot hold it open.
            admission.whenCompleteAsync((ignored, failure) -> {
                if (!result.isDone()) fail(new Retry("admission cancelled"));
            }, server);
        }
        if (present() && !placed.hasDisconnected())
            placed.connection.onDisconnect(new DisconnectionDetails(Component.literal("Companion left")));
    }
}
