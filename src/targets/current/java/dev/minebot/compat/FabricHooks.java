package dev.minebot.compat;

import java.util.function.BiConsumer;
import java.util.function.Consumer;
import net.fabricmc.fabric.api.entity.event.v1.ServerEntityLevelChangeEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLevelEvents;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

/** Server events and payload directions for Fabric 26.x. */
public final class FabricHooks {
    private FabricHooks() {}

    public static void onUnload(BiConsumer<MinecraftServer, ServerLevel> callback) {
        ServerLevelEvents.UNLOAD.register(callback::accept);
    }

    public static void onTransfer(Consumer<ServerPlayer> callback) {
        ServerEntityLevelChangeEvents.AFTER_PLAYER_CHANGE_LEVEL.register(
                (player, from, to) -> callback.accept(player));
    }

    public static PayloadTypeRegistry<RegistryFriendlyByteBuf> toServer() {
        return PayloadTypeRegistry.serverboundPlay();
    }

    public static PayloadTypeRegistry<RegistryFriendlyByteBuf> toClient() {
        return PayloadTypeRegistry.clientboundPlay();
    }
}
