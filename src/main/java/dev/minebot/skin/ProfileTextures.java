package dev.minebot.skin;

import com.google.common.collect.ImmutableMultimap;
import com.mojang.authlib.GameProfile;
import com.mojang.authlib.properties.PropertyMap;
import dev.minebot.bot.BotRegistry.Binding;

/** Construct only the registered identity. Never reuse a skin supplier's profile or other properties. */
public final class ProfileTextures {
    private ProfileTextures() {}

    /** Read the current verified selection on the server thread, after all asynchronous admission work. */
    public static GameProfile forJoin(Binding binding, SkinService skins) {
        var properties = skins.texture(binding.id())
                .map(texture -> new PropertyMap(ImmutableMultimap.of("textures", texture)))
                .orElse(PropertyMap.EMPTY);
        return new GameProfile(binding.body(), binding.name(), properties);
    }
}
