package dev.minebot.compat;

import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;

/** The client receives this transient attribute in the pairing bundle, even with a real team. */
public final class NativeNameTag {
    private static final AttributeModifier HIDE = new AttributeModifier(Identifier.parse("minebot:hide_internal_name"),
            -1, AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL);
    private final ServerPlayer body;

    public NativeNameTag(ServerPlayer body) {
        this.body = body;
        body.getAttribute(Attributes.NAME_TAG_DISTANCE).addOrUpdateTransientModifier(HIDE);
    }

    public boolean available() { return body.getAttributeValue(Attributes.NAME_TAG_DISTANCE) == 0; }
    public void tracking(ServerPlayer viewer, boolean start) {}
    public void sync() {}
    public void clear() {}
}
