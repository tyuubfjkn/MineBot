package dev.minebot.skin;

import com.mojang.authlib.GameProfile;
import com.mojang.authlib.minecraft.MinecraftSessionService;
import com.mojang.authlib.yggdrasil.ProfileResult;
import com.mojang.authlib.yggdrasil.response.NameAndId;

final class SkinAuthFixture {
    static final Class<MinecraftSessionService> SESSION_TYPE = MinecraftSessionService.class;

    static ProfileResult result(GameProfile profile) { return new ProfileResult(profile); }
    static NameAndId entry(GameProfile profile) { return new NameAndId(profile.id(), profile.name()); }
}
