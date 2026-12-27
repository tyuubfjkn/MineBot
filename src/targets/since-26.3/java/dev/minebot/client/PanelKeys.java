package dev.minebot.client;

import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingContext;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;

final class PanelKeys {
    private PanelKeys() {}

    static KeyMapping register(KeyMapping key) {
        return KeyMappingHelper.registerKeyMapping(key, new KeyMappingContext() {
            @Override public boolean isActive(Minecraft mc) {
                return KeyMappingContext.IN_GAME.isActive(mc) && MineBotClient.current(mc, mc.getConnection()) != null;
            }
            @Override public boolean conflicts(KeyMappingContext other) {
                return other == this || KeyMappingContext.IN_GAME.conflicts(other);
            }
        });
    }
}
