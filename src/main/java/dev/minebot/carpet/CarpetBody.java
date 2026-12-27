package dev.minebot.carpet;

import carpet.patches.EntityPlayerMPFake;
import carpet.patches.FakeClientConnection;
import dev.minebot.bot.BotId;
import dev.minebot.bot.BotRegistry;
import dev.minebot.bot.BotRegistry.Binding;
import dev.minebot.bot.SurvivalRestore;
import dev.minebot.mixin.ListenerConnection;
import dev.minebot.skin.ProfileTextures;
import dev.minebot.skin.SkinService;
import dev.minebot.world.WorldWatch;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.BooleanSupplier;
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
import net.minecraft.server.network.ClientDebugInfo;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.players.NameAndId;
import net.minecraft.world.entity.player.PlayerModelPart;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.AbstractBedBlock;
import net.minecraft.world.level.portal.TeleportTransition;

/** One admission attempt. Only this instance may remove the exact body it placed. */
public final class CarpetBody {
    private static final Pattern NAMESPACE = Pattern.compile("MB-[A-Za-z0-9_]{1,13}", Pattern.CASE_INSENSITIVE);
    private static final ScopedValue<ServerPlayer> RESPAWNING = ScopedValue.newInstance();
    private final MinecraftServer server;
    private final Binding binding;
    private final SurvivalRestore restore;
    private final BooleanSupplier current;
    private EntityPlayerMPFake placed;

    public CarpetBody(MinecraftServer server, Binding binding, SurvivalRestore restore, BooleanSupplier current) {
        this.server = server;
        this.binding = binding;
        this.restore = restore;
        this.current = current;
    }

    public static boolean reserved(String name) { return NAMESPACE.matcher(name).matches(); }

    public static boolean fake(ServerPlayer player) { return player instanceof EntityPlayerMPFake; }

    public static boolean fakeConnection(Connection connection) { return connection instanceof FakeClientConnection; }

    public static boolean matches(ServerPlayer player, Binding binding) {
        return fake(player) && binding.body().equals(player.getUUID())
                && player.nameAndId().equals(new NameAndId(binding.body(), binding.name()));
    }

    public CompletionStage<ServerPlayer> spawn(BotId id, SkinService skins) {
        // Capture even a concurrent profile-store failure in the admission stage for normal claim cleanup.
        var verified = CompletableFuture.completedFuture(id).thenCompose(skins::restore);
        return restore.admission().thenCombineAsync(verified, (returning, ignored) -> {
            if (!binding.id().equals(id) || placed != null || !current.getAsBoolean())
                throw new IllegalStateException("Companion admission failed");
            var level = server.overworld();
            var players = server.getPlayerList();
            var owner = BotRegistry.local(binding) ? localOwner(level) : null;
            // A reset may have invalidated the earlier verification while the body was loading.
            var profile = ProfileTextures.forJoin(binding, skins);
            if (players.getPlayer(binding.body()) != null || players.getPlayerByName(binding.name()) != null
                    || level.getEntityInAnyDimension(binding.body()) != null || players.isOp(new NameAndId(profile))
                    || !returning && server.services().nameToIdCache().get(binding.body()).isPresent())
                throw new IllegalStateException("Identity unavailable");

            // createFake does profile lookup and overwrites position and health. Construct an exact non-shadow instead.
            var options = companionOptions();
            var body = EntityPlayerMPFake.respawnFake(server, level, profile, options);
            boolean respawn = returning && restore.load(body);
            if (!returning) {
                var camp = binding.camp();
                BlockPos pos = owner == null ? new BlockPos(camp.x(), camp.y(), camp.z())
                        : WorldWatch.localCamp(owner).orElseThrow(() -> new IllegalStateException("No safe ground"));
                if (owner == null && (!camp.dimension().equals("minecraft:overworld") || !clearSpawn(level, pos)))
                    throw new IllegalStateException("Camp unavailable");
                body.snapTo(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5, 0, 0);
            } else if (respawn) {
                // Vanilla PlayerList.respawn before placement. Never place a corpse at its death coordinates.
                var config = body.getRespawnConfig();
                var point = config == null ? server.getRespawnData() : config.respawnData();
                if (point.dimension() != Level.OVERWORLD || !available(level, point.pos())
                        || config != null && !loadedRespawnArea(level, point.pos()))
                    throw new IllegalStateException("Respawn point unavailable");
                var dead = body;
                var transition = ScopedValue.where(RESPAWNING, dead).call(() ->
                        dead.findRespawnPositionAndUseSpawnBlock(true, TeleportTransition.DO_NOTHING));
                if (transition.newLevel() != level) throw new IllegalStateException("Wrong dimension");
                var next = EntityPlayerMPFake.respawnFake(server, level, profile, options);
                next.restoreFrom(body, false);
                if (!transition.missingRespawnBlock()) next.copyRespawnPosition(body);
                next.snapTo(transition.position(), transition.yRot(), transition.xRot());
                body = next;
            }
            if (!matches(body, binding) || !available(level, body.blockPosition())
                    || !level.noCollision(body) || !current.getAsBoolean())
                throw new IllegalStateException("Placement unavailable");
            // Vanilla noCollision ignores ordinary players. Check the actual hitboxes at placement time.
            for (ServerPlayer player : level.players()) {
                if (body.getBoundingBox().intersects(player.getBoundingBox()))
                    throw new IllegalStateException("Camp occupied");
            }
            placed = body;
            restore.onJoin(body, respawn);
            players.placeNewPlayer(new FakeClientConnection(PacketFlow.SERVERBOUND), body,
                    new CommonListenerCookie(profile, 0, options, false, new ClientDebugInfo()));
            body.connection.handleAcceptPlayerLoad(new ServerboundPlayerLoadedPacket());
            if (!returning) {
                body.setOnGround(true);
                if (body.gameMode() != GameType.SURVIVAL) body.setGameMode(GameType.SURVIVAL);
            }
            return body;
        }, server);
    }

    private ServerPlayer localOwner(ServerLevel level) {
        var profile = server.getSingleplayerProfile();
        var owner = server.getPlayerList().getPlayer(binding.owner());
        if (server.isDedicatedServer() || server.isPublished() || profile == null || owner == null
                || !owner.nameAndId().equals(new NameAndId(profile)) || owner.level() != level
                || fake(owner) || !owner.isAlive() || owner.isRemoved() || owner.hasDisconnected()
                || owner.gameMode() != GameType.SURVIVAL || owner.connection == null
                || owner.connection.player != owner || !owner.connection.isAcceptingMessages())
            throw new IllegalStateException("Local owner unavailable");
        var connection = ((ListenerConnection) owner.connection).minebot$connection();
        if (!connection.isMemoryConnection() || fakeConnection(connection))
            throw new IllegalStateException("Local connection unavailable");
        return owner;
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

    public static boolean resolvingWorldSpawn(ServerPlayer player) {
        return RESPAWNING.isBound() && RESPAWNING.get() == player;
    }

    public static boolean clearSpawn(ServerLevel level, BlockPos pos) {
        return level.dimension() == Level.OVERWORLD && available(level, pos)
                && level.isEmptyBlock(pos) && level.isEmptyBlock(pos.above())
                && level.getBlockState(pos.below()).isSolidRender();
    }

    private static boolean available(ServerLevel level, BlockPos pos) {
        return level.isInWorldBounds(pos) && level.isInWorldBounds(pos.above())
                && level.getWorldBorder().isWithinBounds(pos)
                && level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4) != null;
    }

    private static boolean loadedRespawnArea(ServerLevel level, BlockPos head) {
        var chunks = level.getChunkSource();
        var chunk = chunks.getChunkNow(head.getX() >> 4, head.getZ() >> 4);
        if (chunk == null) return false;
        var state = chunk.getBlockState(head);
        if (!(state.getBlock() instanceof AbstractBedBlock)) return true;
        // Vanilla checks both halves, their one-block perimeter (also below bunk beds),
        // and an extra block around each candidate for BlockCollisions.
        var foot = head.relative(state.getValue(AbstractBedBlock.FACING).getOpposite());
        int minX = (Math.min(head.getX(), foot.getX()) - 2) >> 4;
        int maxX = (Math.max(head.getX(), foot.getX()) + 2) >> 4;
        int minZ = (Math.min(head.getZ(), foot.getZ()) - 2) >> 4;
        int maxZ = (Math.max(head.getZ(), foot.getZ()) + 2) >> 4;
        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) {
                if (chunks.getChunkNow(x, z) == null) return false;
            }
        }
        return true;
    }

    public boolean present() {
        return placed != null && server.getPlayerList().getPlayer(binding.body()) == placed;
    }

    public boolean owns(ServerPlayer player) {
        return player != null && player == placed && present() && matches(player, binding)
                && !player.hasDisconnected() && !player.isRemoved() && player.gameMode() == GameType.SURVIVAL
                && !server.getPlayerList().isOp(player.nameAndId());
    }

    /** Invoke the fake listener directly on the server thread, including during shutdown when queued kills may not run. */
    public void disconnect() {
        if (present() && !placed.hasDisconnected())
            placed.connection.onDisconnect(new DisconnectionDetails(Component.literal("Companion left")));
    }
}
