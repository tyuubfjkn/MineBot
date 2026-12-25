package dev.minebot.carpet;

import carpet.patches.EntityPlayerMPFake;
import carpet.patches.FakeClientConnection;
import com.mojang.authlib.GameProfile;
import dev.minebot.bot.BotId;
import dev.minebot.bot.BotRegistry.Binding;
import java.util.concurrent.CompletionStage;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;
import net.minecraft.core.BlockPos;
import net.minecraft.network.DisconnectionDetails;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.players.NameAndId;
import net.minecraft.world.level.GameType;

/** One admission attempt. Only this instance may remove the exact body it placed. */
public final class CarpetBody {
    private static final Pattern NAMESPACE = Pattern.compile("MB-[A-Za-z0-9_]{1,13}", Pattern.CASE_INSENSITIVE);
    private final MinecraftServer server;
    private final Binding binding;
    private final CompletionStage<Boolean> admission;
    private final BooleanSupplier current;
    private EntityPlayerMPFake placed;

    public CarpetBody(MinecraftServer server, Binding binding, CompletionStage<Boolean> admission, BooleanSupplier current) {
        this.server = server;
        this.binding = binding;
        this.admission = admission;
        this.current = current;
    }

    public static boolean reserved(String name) { return NAMESPACE.matcher(name).matches(); }

    public static boolean fake(ServerPlayer player) { return player instanceof EntityPlayerMPFake; }

    public static boolean matches(ServerPlayer player, Binding binding) {
        return fake(player) && binding.body().equals(player.getUUID())
                && player.nameAndId().equals(new NameAndId(binding.body(), binding.name()));
    }

    public CompletionStage<ServerPlayer> spawn(BotId id) {
        return admission.thenApplyAsync(clear -> {
            if (!clear || !binding.id().equals(id) || placed != null || !current.getAsBoolean())
                throw new IllegalStateException("Companion admission failed");
            var level = server.overworld();
            var camp = binding.camp();
            BlockPos pos = new BlockPos(camp.x(), camp.y(), camp.z());
            if (!camp.dimension().equals("minecraft:overworld") || !level.isInWorldBounds(pos)
                    || !level.isInWorldBounds(pos.above()) || !level.getWorldBorder().isWithinBounds(pos)
                    || !level.getChunkSource().hasChunk(camp.x() >> 4, camp.z() >> 4)
                    || !level.isEmptyBlock(pos) || !level.isEmptyBlock(pos.above())
                    || !level.getBlockState(pos.below()).isSolidRender())
                throw new IllegalStateException("Camp unavailable");
            var players = server.getPlayerList();
            var profile = new GameProfile(binding.body(), binding.name());
            if (players.getPlayer(binding.body()) != null || players.getPlayerByName(binding.name()) != null
                    || level.getEntityInAnyDimension(binding.body()) != null || players.isOp(new NameAndId(profile))
                    || server.services().nameToIdCache().get(binding.body()).isPresent())
                throw new IllegalStateException("Identity unavailable");

            // createFake does profile lookup and overwrites position and health. Construct an exact non-shadow instead.
            var body = EntityPlayerMPFake.respawnFake(server, level, profile, ClientInformation.createDefault());
            body.snapTo(camp.x() + 0.5, camp.y(), camp.z() + 0.5, 0, 0);
            if (!matches(body, binding) || !level.noCollision(body) || !current.getAsBoolean())
                throw new IllegalStateException("Placement unavailable");
            // Vanilla noCollision ignores ordinary players. Check the actual hitboxes at placement time.
            for (ServerPlayer player : level.players()) {
                if (body.getBoundingBox().intersects(player.getBoundingBox()))
                    throw new IllegalStateException("Camp occupied");
            }
            placed = body;
            players.placeNewPlayer(new FakeClientConnection(PacketFlow.SERVERBOUND), body,
                    CommonListenerCookie.createInitial(profile, false));
            body.setOnGround(true);
            if (body.gameMode() != GameType.SURVIVAL) body.setGameMode(GameType.SURVIVAL);
            return body;
        }, server);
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
