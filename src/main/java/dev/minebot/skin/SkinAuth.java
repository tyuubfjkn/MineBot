package dev.minebot.skin;

import com.mojang.authlib.GameProfile;
import com.mojang.authlib.minecraft.MinecraftProfileTextures;
import com.mojang.authlib.properties.Property;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.server.Services;

/** Authlib renamed its session and lookup types. Keep them local to the worker adapter. */
public interface SkinAuth {
    record Source(UUID id, String name) {}

    Optional<Source> findProfileByName(String name);
    GameProfile fetchProfile(UUID id, boolean secure);
    Property getPackedTextures(GameProfile profile);
    MinecraftProfileTextures unpackTextures(Property property);

    static SkinAuth from(Services services) {
        // Retain only authlib services. Never pass the game server or a player to a worker.
        var names = services.profileRepository();
        var sessions = services.sessionService();
        return new SkinAuth() {
            @Override public Optional<Source> findProfileByName(String name) {
                return names.findProfileByName(name).map(entry -> new Source(entry.id(), entry.name()));
            }

            @Override public GameProfile fetchProfile(UUID id, boolean secure) {
                var result = sessions.fetchProfile(id, secure);
                return result == null ? null : result.profile();
            }

            @Override public Property getPackedTextures(GameProfile profile) {
                return sessions.getPackedTextures(profile);
            }

            @Override public MinecraftProfileTextures unpackTextures(Property property) {
                return sessions.unpackTextures(property);
            }
        };
    }
}
