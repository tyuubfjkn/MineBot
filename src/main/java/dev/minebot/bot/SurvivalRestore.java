package dev.minebot.bot;

import dev.minebot.bot.BotRegistry.Binding;
import dev.minebot.carpet.CarpetBody;
import dev.minebot.compat.WorldApi;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.phys.Vec3;
import org.slf4j.LoggerFactory;

/** One session. Hook dispatch uses object identity, never an actor-supplied UUID or name. */
public final class SurvivalRestore {
    private static final String KEEP_RULE = "minebot:keep_inventory";
    private static final Map<ServerPlayer, SurvivalRestore> LIVE =
            Collections.synchronizedMap(new IdentityHashMap<>());
    private final BodySave save;
    private final Binding binding;
    private CompletableFuture<BodySave.Admission> admission;
    private CompletableFuture<Void> settlement;
    private ServerPlayer player;
    private Boolean keepOnDeath;
    private boolean removing;
    private CompoundTag expected;

    SurvivalRestore(Path world, Binding binding, CompletableFuture<Void> previous, Executor io) {
        this.binding = binding;
        save = new BodySave(world, binding);
        admission = CompletableFuture.supplyAsync(() -> {
            previous.join(); // Only on the admission worker. A leave followed immediately by join is ordered.
            try {
                return save.claim();
            } catch (IOException ex) {
                throw new UncheckedIOException(ex);
            }
        }, io);
    }

    public CompletableFuture<Boolean> admission() {
        return admission.thenApply(a -> a.tag() != null);
    }

    /** Before placement, only after the admission and live binding checks. */
    public boolean load(ServerPlayer bot) {
        var data = admission.getNow(null);
        var tag = data.tag();
        if (data.respawn() && !tag.getBoolean(KEEP_RULE).orElseThrow()
                .equals(bot.level().getGameRules().get(GameRules.KEEP_INVENTORY)))
            throw new IllegalStateException("Inventory rule changed since death");
        var problems = new ProblemReporter.Collector();
        bot.load(TagValueInput.create(problems, bot.registryAccess(), tag));
        if (WorldApi.hasProblems(problems) || !CarpetBody.matches(bot, binding)
                || bot.gameMode() != GameType.SURVIVAL || !bot.isAlive()
                || bot.getHealth() != tag.getFloatOr("Health", -1)
                || bot.getFoodData().getFoodLevel() != tag.getIntOr("foodLevel", -1)
                || !bot.position().equals(tag.read("Pos", Vec3.CODEC).orElseThrow()))
            throw new IllegalStateException("Cannot restore player");
        return data.respawn();
    }

    public void onJoin(ServerPlayer bot, boolean respawn) {
        if (player != null || !CarpetBody.matches(bot, binding) || admission.getNow(null).respawn() != respawn)
            throw new IllegalStateException("Invalid placement");
        player = bot;
        admission = null;
        LIVE.put(bot, this);
    }

    public static boolean managed(ServerPlayer bot) {
        return LIVE.containsKey(bot);
    }

    public static BotId managedId(ServerPlayer bot) {
        var state = LIVE.get(bot);
        return state == null ? null : state.binding.id();
    }

    // Carpet resets health before the queued disconnect, so isAlive() alone cannot guard displays.
    boolean died() { return keepOnDeath != null; }

    public static void onDeath(ServerPlayer bot) {
        var state = LIVE.get(bot);
        if (state != null) {
            state.expected = null;
            state.keepOnDeath = bot.level().getGameRules().get(GameRules.KEEP_INVENTORY);
        }
    }

    public static void onRemoving(ServerPlayer bot) {
        var state = LIVE.get(bot);
        if (state != null) state.removing = true;
    }

    /** Called on the exact vanilla output before compression, only during removal. */
    public static void onSave(ServerPlayer bot, CompoundTag tag, ProblemReporter.Collector problems) {
        var state = LIVE.get(bot);
        if (state == null || !state.removing) return;
        state.expected = null;
        if (WorldApi.hasProblems(problems) || !CarpetBody.matches(bot, state.binding)
                || bot.gameMode() != GameType.SURVIVAL || !(bot.getHealth() > 0)
                || state.keepOnDeath == null && !bot.isAlive()
                || Boolean.FALSE.equals(state.keepOnDeath) && !bot.getInventory().isEmpty()) return;
        if (state.keepOnDeath != null) tag.putBoolean(KEEP_RULE, state.keepOnDeath);
        state.save.stamp(tag, state.keepOnDeath != null);
        state.expected = tag.copy();
    }

    public static void onRemoved(ServerPlayer bot) {
        var state = LIVE.remove(bot);
        if (state == null || state.expected == null
                || bot.level().getServer().getPlayerList().getPlayer(bot.getUUID()) != null) return;
        var tag = state.expected;
        state.expected = null;
        boolean dead = state.keepOnDeath != null;
        var save = state.save;
        state.settlement = reportFailure(CompletableFuture.runAsync(() -> {
            try {
                save.confirm(tag, dead);
            } catch (IOException ex) {
                throw new UncheckedIOException(ex);
            }
        }), "Could not verify companion logout against saved player data.");
    }

    // No verified removal means the claim stays ACTIVE. A never-placed body can release its own claim.
    CompletableFuture<Void> finish() {
        if (settlement != null) return settlement;
        if (player != null) {
            LIVE.remove(player);
            String diagnostic = "Missing or invalid companion logout evidence.";
            settlement = reportFailure(CompletableFuture.failedFuture(new IllegalStateException(diagnostic)), diagnostic);
        } else {
            var journal = save;
            settlement = reportFailure(admission.handleAsync((data, failure) -> {
                if (data != null) {
                    try {
                        journal.cancel(data);
                    } catch (IOException ex) {
                        throw new UncheckedIOException(ex);
                    }
                }
                return null;
            }), "Could not release unused companion claim.");
        }
        return settlement;
    }

    private static CompletableFuture<Void> reportFailure(CompletableFuture<Void> settlement, String diagnostic) {
        return settlement.whenCompleteAsync((ignored, error) -> {
            if (error != null) LoggerFactory.getLogger(SurvivalRestore.class)
                    .error("{} Automatic recovery disabled. Preserve the world and inspect ACTIVE claims "
                            + "in minebot/*.state alongside the player saves.", diagnostic);
        });
    }
}
