package dev.minebot.skill;

import dev.minebot.MineBot;
import dev.minebot.bot.SurvivalRestore;
import dev.minebot.carpet.ActionDriver;
import dev.minebot.task.Ticket;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;

/** Server thread only. The item carries an ephemeral receipt, never an inventory copy or a player. */
public final class MiningDrops {
    public interface Carrier {
        Receipt minebot$receipt();
        void minebot$receipt(Receipt receipt);
    }

    final DropLedger<Item> ledger;
    private final Map<Item, Integer> minimum = new HashMap<>();

    public MiningDrops(Ticket ticket) { ledger = new DropLedger<>(ticket); }

    // Only the exact playerDestroy invocation and its copied tool can authorize a loot iteration.
    private record Harvest(MiningDrops drops, Ticket ticket, ServerPlayer player, BlockPos pos, ItemStack tool) {}
    private static final ScopedValue<MiningDrops> ORDER = ScopedValue.newInstance();
    private static final ScopedValue<Harvest> HARVEST = ScopedValue.newInstance();
    private static final ScopedValue<ItemStack> LOOT = ScopedValue.newInstance();

    boolean dig(ActionDriver driver, ServerPlayer bot, BlockPos pos, ItemStack tool, BlockState ore) {
        // Creative has no vanilla harvest. Keep the same guarded break without a loot scope or reservation.
        if (bot.isCreative()) return driver.breakOre(bot, pos);
        if (!ScopedValue.where(ORDER, this).call(() -> driver.breakOre(bot, pos))) return false;
        var maximum = new HashMap<Item, Integer>();
        MiningTool.reserve(maximum, tool, ore);
        maximum.forEach(ledger::commitRoll);
        return true;
    }

    public static void harvest(ServerPlayer player, BlockPos pos, ItemStack tool, Runnable vanilla) {
        var ticket = ActionDriver.authorizedDrop(player, pos);
        if (ticket == null || !ORDER.isBound() || !ORDER.get().ledger.sameOrder(ticket)) {
            vanilla.run();
            return;
        }
        ScopedValue.where(HARVEST, new Harvest(ORDER.get(), ticket, player, pos, tool)).run(vanilla);
    }

    public static Consumer<ItemStack> trace(Level level, BlockPos pos, Entity entity, ItemStack tool,
                                             Consumer<ItemStack> vanilla) {
        var harvest = HARVEST.isBound() ? HARVEST.get() : null;
        if (harvest == null || harvest.player() != entity || entity.level() != level
                || !harvest.pos().equals(pos) || harvest.tool() != tool || LOOT.isBound()) return vanilla;
        return stack -> ScopedValue.where(LOOT, stack).run(() -> vanilla.accept(stack));
    }

    public static boolean insert(Entity entity, BooleanSupplier vanilla) {
        if (!(entity instanceof ItemEntity drop) || !LOOT.isBound() || LOOT.get() != drop.getItem())
            return vanilla.getAsBoolean();
        var harvest = HARVEST.get();
        var stack = drop.getItem();
        var kind = stack.getItem();
        int count = stack.getCount();
        // Suppress nested spawns in entity-load listeners, even if they reuse the item reference.
        boolean added = ScopedValue.where(LOOT, ItemStack.EMPTY).call(vanilla::getAsBoolean);
        var drops = harvest.drops();
        if (!added || drop.isRemoved() || !matches(drop.getItem(), kind) || drop.getItem().getCount() != count) {
            drops.ledger.freeze();
        } else {
            drops.ledger.spawn(harvest.ticket(), drop.getUUID(), kind, count);
            ((Carrier) drop).minebot$receipt(new Receipt(drops, harvest.ticket(), harvest.pos(), drop.getUUID(), kind, count));
        }
        return added;
    }

    static boolean matches(ItemStack stack, Item kind) {
        return stack.is(kind) && ItemStack.isSameItemSameComponents(stack, new ItemStack(kind));
    }

    private static int held(Inventory inventory, Item kind) {
        int total = 0;
        for (var stack : inventory.getNonEquipmentItems()) if (matches(stack, kind)) total += stack.getCount();
        return total;
    }

    public boolean sameOrder(Ticket ticket) { return ledger.sameOrder(ticket); }
    public int collected(UUID run) { return ledger.collected(run); }

    public int deliverable(ServerPlayer bot) {
        verify(bot);
        if (ledger.frozen()) throw new IllegalArgumentException("Mixed or unverified drops. I will keep them.");
        return ledger.total();
    }

    public void verify(ServerPlayer bot) {
        if (ledger.total() == 0) return;
        for (var entry : minimum.entrySet())
            if (held(bot.getInventory(), entry.getKey()) < entry.getValue()) ledger.freeze();
    }

    void spent(Item kind, int amount) {
        if (ledger.available(kind) == 0) minimum.remove(kind);
        else minimum.computeIfPresent(kind, (key, n) -> n - amount);
    }

    public static final class Receipt {
        private final MiningDrops drops;
        private final Ticket ticket;
        private final BlockPos source;
        private final UUID id;
        private final Item kind;
        private int remaining;
        private int collected;

        private Receipt(MiningDrops drops, Ticket ticket, BlockPos source, UUID id, Item kind, int count) {
            this.drops = drops;
            this.ticket = ticket;
            this.source = source.immutable();
            this.id = id;
            this.kind = kind;
            remaining = count;
        }

        public void mixed() { drops.ledger.freeze(); }

        public boolean pickup(ItemEntity item, Player player, ItemStack stack, BooleanSupplier vanilla) {
            if (!id.equals(item.getUUID()) || item.getItem() != stack || stack.getCount() != remaining
                    || !matches(stack, kind)) {
                mixed();
                return vanilla.getAsBoolean();
            }
            var picker = player instanceof ServerPlayer bot ? SurvivalRestore.managedId(bot) : null;
            boolean own = ticket.bot().equals(picker);
            // A nearby companion can be stationary and still receive a vanilla playerTouch.
            // Defer only this attributed stack while its original miner holds the exact live claim.
            if (!own && picker != null && !drops.ledger.frozen() && player instanceof ServerPlayer bot) {
                var sessions = MineBot.sessions(bot.level().getServer()).orElse(null);
                if (sessions != null && sessions.reservations().owns(ticket, source)
                        && sessions.body(ticket.bot()).filter(miner -> miner.level() == bot.level()).isPresent())
                    return false;
            }
            int before = own ? held(player.getInventory(), kind) : 0;
            boolean accepted = vanilla.getAsBoolean();
            int taken = remaining - stack.getCount();
            remaining = stack.getCount();
            if (!own || taken == 0 || drops.ledger.frozen()) return accepted;
            // 26.4 Inventory.add can return false after a partial move and a final no-progress pass.
            // Keep its result for vanilla, but credit only a matching transfer on this same stack.
            if (taken < 0 || item.getItem() != stack || !id.equals(item.getUUID())
                    || remaining > 0 && !matches(stack, kind)
                    || held(player.getInventory(), kind) != before + taken
                    || before < drops.minimum.getOrDefault(kind, 0)) {
                mixed();
                return accepted;
            }
            collected += taken;
            drops.ledger.credit(ticket, id, collected);
            drops.minimum.put(kind, before + taken);
            return accepted;
        }
    }
}
