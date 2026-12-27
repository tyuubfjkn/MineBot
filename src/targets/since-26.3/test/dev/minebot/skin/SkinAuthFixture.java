package dev.minebot.skin;

import com.mojang.authlib.GameProfile;
import com.mojang.authlib.minecraft.SessionService;
import com.mojang.authlib.services.ProfileResult;
import com.mojang.authlib.services.response.NameAndId;

final class SkinAuthFixture {
    static final Class<SessionService> SESSION_TYPE = SessionService.class;

    static ProfileResult result(GameProfile profile) { return new ProfileResult(profile); }
    static NameAndId entry(GameProfile profile) { return new NameAndId(profile.id(), profile.name()); }
}
