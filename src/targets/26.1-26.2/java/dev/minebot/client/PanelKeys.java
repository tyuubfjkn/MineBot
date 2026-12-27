package dev.minebot.client;

import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.client.KeyMapping;

final class PanelKeys {
    private PanelKeys() {}

    static KeyMapping register(KeyMapping key) {
        // Fabric 26.1–26.2 lacks key contexts. MineBotClient checks the screen and session on every click.
        return KeyMappingHelper.registerKeyMapping(key);
    }
}
