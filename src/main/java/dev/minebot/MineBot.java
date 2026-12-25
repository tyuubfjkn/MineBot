package dev.minebot;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;

public final class MineBot implements ModInitializer {
    private static volatile boolean ready;

    @Override
    public void onInitialize() {
        ServerTickEvents.START_SERVER_TICK.register(server -> onServerTick());
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> ready = false);
    }

    public static boolean ready() {
        return ready;
    }

    public static void onServerTick() {
        ready = true;
    }
}
