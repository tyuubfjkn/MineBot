package dev.minebot.compat;

import java.util.function.BiConsumer;
import java.util.function.Consumer;
import net.fabricmc.fabric.api.entity.event.v1.ServerEntityWorldChangeEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerWorldEvents;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

/** Server events and payload directions for Fabric 1.21.11. */
public final class FabricHooks {
    private FabricHooks() {}

    public static void onUnload(BiConsumer<MinecraftServer, ServerLevel> callback) {
        ServerWorldEvents.UNLOAD.register(callback::accept);
    }

    public static void onTransfer(Consumer<ServerPlayer> callback) {
        ServerEntityWorldChangeEvents.AFTER_PLAYER_CHANGE_WORLD.register(
                (player, from, to) -> callback.accept(player));
    }

    public static PayloadTypeRegistry<RegistryFriendlyByteBuf> toServer() {
        return PayloadTypeRegistry.playC2S();
    }

    public static PayloadTypeRegistry<RegistryFriendlyByteBuf> toClient() {
        return PayloadTypeRegistry.playS2C();
    }
}
