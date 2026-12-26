package dev.minebot.skill;

import dev.minebot.bot.SessionManager;
import dev.minebot.task.Outcome;
import dev.minebot.task.Outcome.State;
import dev.minebot.task.TaskSlot;
import dev.minebot.task.Ticket;
import net.minecraft.commands.arguments.EntityAnchorArgument;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Prediction;

/** One real inventory split and survival throw per tick. No assumption about who collects it. */
public final class Deliver {
    private final SessionManager sessions;
    private final MiningDrops drops;

    public Deliver(SessionManager sessions, MiningDrops drops) {
        this.sessions = sessions;
        this.drops = drops;
    }

    public static String quantity(int n) {
        return n == 1 ? "1 item" : n + " items";
    }

    public Outcome tick(Ticket t, ServerPlayer owner) {
        var slot = sessions.task(t.bot()).orElse(null);
        if (slot == null || !slot.isCurrent(t) || !slot.plan().getFirst().action().equals("deliver")
                || sessions.owner(t.bot()).orElse(null) != owner)
            return new Outcome(State.CANCELLED, "Stale delivery", 0);
        var bot = sessions.body(t.bot()).orElseThrow();
        if (!sessions.guard().allowHandoff(t.bot(), t))
            return finish(slot, t, owner, State.BLOCKED, "Come closer and clear the way");
        bot.lookAt(EntityAnchorArgument.Anchor.EYES, owner.position().add(0, 0.7, 0));
        drops.verify(bot);
        var ledger = drops.ledger;
        var inv = bot.getInventory();
        int left = slot.plan().getFirst().count() - slot.outcome().completed();
        for (int i = 0; i < inv.getNonEquipmentItems().size(); i++) {
            var stack = inv.getItem(i);
            var kind = stack.getItem();
            int n = Math.min(left, Math.min(stack.getCount(), ledger.available(kind)));
            if (n <= 0 || !MiningDrops.matches(stack, kind)) continue;
            if (!sessions.guard().allowHandoff(t.bot(), t) || !slot.isCurrent(t))
                return finish(slot, t, owner, State.BLOCKED, "Handoff interrupted");
            if (!ledger.reserve(kind, n)) break;
            var split = inv.removeItem(i, n);
            if (split.getCount() == n && MiningDrops.matches(split, kind)) {
                slot.action(t);
                var entity = bot.drop(split, true, Prediction.SERVER_ONLY);
                if (entity != null && bot.level().getEntity(entity.getUUID()) == entity && !entity.isRemoved()
                        && entity.getItem().getCount() == n && MiningDrops.matches(entity.getItem(), kind)) {
                    ledger.tossed();
                    drops.spent(kind, n);
                    if (!slot.progress(t, slot.outcome().completed() + n)) return slot.outcome();
                    if (left == n) return finish(slot, t, owner, State.DONE, "Pick up the drops");
                    return slot.outcome();
                }
            }
            ledger.freeze();
            return report(slot, t, owner, State.BLOCKED, "Verified " + quantity(slot.outcome().completed())
                    + " tossed. The last throw's result is unknown. I won't retry it.");
        }
        return finish(slot, t, owner, State.BLOCKED, "I cannot verify the remaining drops");
    }

    private Outcome finish(TaskSlot slot, Ticket t, ServerPlayer owner, State state, String reason) {
        var message = "Tossed " + quantity(slot.outcome().completed()) + ". " + reason + ".";
        return report(slot, t, owner, state, message);
    }

    private Outcome report(TaskSlot slot, Ticket t, ServerPlayer owner, State state, String message) {
        if (slot.finish(t, state, message) && sessions.owner(t.bot()).orElse(null) == owner)
            owner.sendSystemMessage(Component.literal(sessions.registry().displayName(owner.getUUID(), t.bot())
                    + " · " + message));
        return slot.outcome();
    }
}
