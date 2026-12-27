package dev.minebot.client;

import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.client.KeyMapping;

final class PanelKeys {
    private PanelKeys() {}

    static KeyMapping register(KeyMapping key) {
        // Fabric lacks key contexts here. MineBotClient checks the screen and session on every click.
        return KeyMappingHelper.registerKeyMapping(key);
    }
}
