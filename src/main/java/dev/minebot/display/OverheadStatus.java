package dev.minebot.display;

import dev.minebot.bot.BotId;
import dev.minebot.bot.SessionManager;
import dev.minebot.carpet.CarpetBody;
import dev.minebot.compat.WorldApi;
import dev.minebot.mixin.DisplaySettings;
import dev.minebot.mixin.DisplayText;
import dev.minebot.survival.Needs;
import dev.minebot.survival.Vitals;
import dev.minebot.task.Outcome;
import dev.minebot.task.TaskSlot;
import dev.minebot.world.WorldWatch;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;
import net.fabricmc.fabric.api.networking.v1.PlayerLookup;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket;
import net.minecraft.network.protocol.game.ClientboundEntityPositionSyncPacket;
import net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.EntityAttachment;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/** Server thread only. A display has a vanilla entity ID but is never inserted into the level. */
public final class OverheadStatus {
    private static final Outcome THINKING = new Outcome(Outcome.State.PENDING, "", 0);
    private final SessionManager sessions;
    private final Map<BotId, Label> labels = new HashMap<>();
    private final boolean enabled = Boolean.parseBoolean(System.getProperty("minebot.overhead", "true"));

    public OverheadStatus(SessionManager sessions) { this.sessions = sessions; }

    public void tick(BotId id, ServerPlayer bot, TaskSlot slot) {
        var name = CompanionName.sync(bot);
        if (!enabled) return;
        var task = slot.outcome();
        if (task.state() != Outcome.State.RUNNING && slot.pending().isPresent()) task = THINKING;
        update(id, name, Vitals.read(bot), task, sessions.guard().alert(id).name());
    }

    private void update(BotId id, String name, Vitals vitals, Outcome task, String alert) {
        var bot = sessions.body(id).orElse(null);
        if (bot == null || !bot.isAlive()) {
            remove(id);
            return;
        }
        var label = labels.get(id);
        if (label == null || label.bot != bot || label.entity.level() != bot.level()) {
            remove(id);
            label = new Label(bot);
            labels.put(id, label);
        }
        if (label.due(name, vitals, task, alert)) {
            var slot = sessions.task(id).orElseThrow();
            var text = StatusText.render(vitals, task, StatusText.total(slot), alert).supplies(sessions.notice(id));
            int missing = slot.pause().map(p -> p.gaps().getOrDefault(Needs.Kind.COBBLESTONE, 0)).orElse(0);
            if (!text.urgent() && missing > 0)
                text = new StatusText(text.vitals(), "Need " + missing + " cobblestone", false);
            label.refresh(name, text);
        }
        label.sync();
    }

    public void remove(BotId id) {
        var label = labels.remove(id);
        if (label != null) label.viewers.values().forEach(label::hide);
    }

    public void stopTracking(ServerPlayer body, ServerPlayer viewer) {
        for (var label : labels.values()) {
            if (body == null || label.bot == body) label.hide(label.viewers.remove(viewer));
        }
    }

    private static final class Label {
        final ServerPlayer bot;
        final Display.TextDisplay entity;
        final Map<ServerPlayer, ServerGamePacketListenerImpl> viewers = new IdentityHashMap<>();
        private StatusText text;
        private String alias;
        private String lastAlert;
        private Outcome.State lastState;
        private boolean low;
        private int sampled;

        Label(ServerPlayer bot) {
            this.bot = bot;
            entity = new Display.TextDisplay(WorldApi.textDisplay(), bot.level());
            // Vanilla flags default to zero, including FLAG_SEE_THROUGH.
            ((DisplaySettings) entity).minebot$billboard(Display.BillboardConstraints.CENTER);
        }

        boolean due(String name, Vitals values, Outcome task, String alert) {
            boolean urgent = !name.equals(alias) || low != values.lowHealth() || !alert.equals(lastAlert)
                    || lastState != task.state() && task.state() == Outcome.State.CANCELLED;
            if (!urgent && bot.tickCount - sampled < 5) return false;
            sampled = bot.tickCount;
            lastState = task.state();
            low = values.lowHealth();
            lastAlert = alert;
            return true;
        }

        void refresh(String name, StatusText next) {
            if (name.equals(alias) && next.equals(text)) return;
            alias = name;
            text = next;
            var activity = Component.literal(next.activity())
                    .withStyle(next.urgent() ? ChatFormatting.RED : ChatFormatting.AQUA);
            ((DisplayText) entity).minebot$text(Component.literal(name + "\n" + next.vitals() + "\n").append(activity));
        }

        void hide(ServerGamePacketListenerImpl connection) {
            if (connection != null && connection.isAcceptingMessages())
                connection.send(new ClientboundRemoveEntitiesPacket(entity.getId()));
        }

        private boolean visible(ServerPlayer viewer, Vec3 anchor) {
            if (viewer == bot || viewer.level() != bot.level() || !viewer.isAlive() || viewer.isRemoved()
                    || CarpetBody.fake(viewer) || !viewer.connection.isAcceptingMessages()
                    || viewer.distanceToSqr(bot) > 16 * 16 || bot.isInvisible() || bot.isInvisibleTo(viewer))
                return false;
            if (!CompanionName.visible(bot)) return false;
            var team = bot.getTeam();
            if (team != null) {
                var other = viewer.getTeam();
                boolean shown = switch (team.getNameTagVisibility()) {
                    case ALWAYS -> true;
                    case NEVER -> false;
                    case HIDE_FOR_OTHER_TEAMS -> other == null || team.isAlliedTo(other);
                    case HIDE_FOR_OWN_TEAM -> other == null || !team.isAlliedTo(other);
                };
                if (!shown) return false;
            }
            var eye = viewer.getEyePosition();
            return WorldWatch.loaded(bot.level(), new AABB(eye, anchor)) && viewer.hasLineOfSight(bot)
                    && bot.level().clip(new ClipContext(eye, anchor, ClipContext.Block.COLLIDER,
                            ClipContext.Fluid.NONE, viewer)).getType() == HitResult.Type.MISS;
        }

        void sync() {
            var attachment = bot.getAttachments().getNullable(EntityAttachment.NAME_TAG, 0, bot.getYRot());
            var name = attachment == null ? new Vec3(0, bot.getBbHeight(), 0) : attachment;
            var anchor = bot.position().add(name).add(0, 0.6, 0);
            boolean moved = !entity.position().equals(anchor);
            if (moved) entity.setPos(anchor);
            var dirty = entity.getEntityData().packDirty();
            var delta = dirty == null ? null : new ClientboundSetEntityDataPacket(entity.getId(), dirty);
            var move = moved ? ClientboundEntityPositionSyncPacket.of(entity) : null;
            var tracking = PlayerLookup.tracking(bot);
            viewers.entrySet().removeIf(entry -> {
                var viewer = entry.getKey();
                if (tracking.contains(viewer) && entry.getValue() == viewer.connection) return false;
                hide(entry.getValue());
                return true;
            });
            for (var viewer : tracking) {
                var connection = viewer.connection;
                if (!visible(viewer, anchor)) {
                    hide(viewers.remove(viewer));
                } else if (viewers.containsKey(viewer)) {
                    if (move != null) connection.send(move);
                    if (delta != null) connection.send(delta);
                } else {
                    viewers.put(viewer, connection);
                    connection.send(new ClientboundAddEntityPacket(entity.getId(), entity.getUUID(),
                            anchor.x, anchor.y, anchor.z, 0, 0, entity.getType(), 0, Vec3.ZERO, 0));
                    connection.send(new ClientboundSetEntityDataPacket(entity.getId(),
                            entity.getEntityData().getNonDefaultValues()));
                }
            }
        }
    }
}
