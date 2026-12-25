package dev.minebot.mixin;

import java.util.Map;
import java.util.UUID;
import net.minecraft.server.players.CachedUserNameToIdResolver;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** The public name lookup can perform HTTP. Only peek at the local cache. */
@Mixin(CachedUserNameToIdResolver.class)
public interface CachedProfiles {
    @Accessor("profilesByName") Map<String, ?> minebot$names();
    @Accessor("profilesByUUID") Map<UUID, ?> minebot$ids();
}
