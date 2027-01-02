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
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.storage.TagValueInput;
import org.slf4j.LoggerFactory;

/** One session. Hook dispatch uses object identity, never an actor-supplied UUID or name. */
public final class SurvivalRestore {
    /** Monotonic diagnostics for a single verified replacement. Disabled in ordinary worlds. */
    public record Timing(long order, long verifiedAt, long selectedAt, long placingAt) {}
    private static final boolean TRACE_TIMING = Boolean.getBoolean("minebot.respawnTiming");
    private static final Map<ServerPlayer, SurvivalRestore> LIVE =
            Collections.synchronizedMap(new IdentityHashMap<>());
    private final BodySave save;
    private final Binding binding;
    private final Executor io;
    private CompletableFuture<Void> anchor = CompletableFuture.completedFuture(null);
    private boolean intent;
    private boolean paying;
    private boolean paid;
    private String spawnReason = "";
    private long verifiedAt;
    private long selectedAt;
    private Timing timing;
    private CompletableFuture<BodySave.Admission> admission;
    private CompletableFuture<Void> settlement;
    private ServerPlayer player;
    private Boolean keepOnDeath;
    private boolean hardcore;
    private long deathOrder;
    private boolean removing;
    private boolean removed;
    private CompoundTag expected;

    SurvivalRestore(Path world, Binding binding, CompletableFuture<Void> previous, Executor io, UUID expectedDeath) {
        this.binding = binding;
        this.io = io;
        save = new BodySave(world, binding);
        admission = CompletableFuture.supplyAsync(() -> {
            previous.join(); // Worker only. Rejoin is ordered behind the previous verified removal.
            try {
                var claim = save.claimExpected(expectedDeath);
                if (TRACE_TIMING && claim.respawn()) verifiedAt = System.nanoTime();
                return claim;
            } catch (IOException ex) {
                throw new UncheckedIOException(ex);
            }
        }, io);
    }

    public CompletableFuture<Boolean> admission() {
        return admission.thenApply(a -> a.tag() != null);
    }

    public ServerLevel savedLevel(MinecraftServer server) {
        var data = admission.getNow(null);
        if (data.respawn() && server.isHardcore()) throw new IllegalStateException("Hardcore death");
        var dimension = data.tag().getStringOr("Dimension", "");
        for (var level : server.getAllLevels()) {
            if (level.dimension().identifier().toString().equals(dimension)) return level;
        }
        throw new IllegalStateException("Saved dimension unavailable");
    }

    public boolean deathRule() {
        return admission.getNow(null).tag().getBoolean(BodySave.KEEP_RULE).orElseThrow();
    }

    public void spawnReason(String reason) {
        spawnReason = reason;
        if (TRACE_TIMING) selectedAt = System.nanoTime();
    }

    public static Timing timing(ServerPlayer player) {
        var state = LIVE.get(player);
        return state == null || state.died() ? null : state.timing;
    }

    static String spawnReason(ServerPlayer player) {
        var state = LIVE.get(player);
        return state == null ? "" : state.spawnReason;
    }

    public CompletableFuture<Void> anchorIntent(String dimension, long point, int charges) {
        if (intent || settlement != null) throw new IllegalStateException("Anchor intent unavailable");
        var claim = admission.getNow(null);
        intent = true;
        anchor = CompletableFuture.runAsync(() -> {
            try {
                save.anchorIntent(claim, dimension, point, charges);
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        }, io);
        return anchor;
    }

    /** From this line through charge verification a cancellation must leave the receipt locked. */
    public void beginPayment() {
        if (!intent || !anchor.isDone() || anchor.isCompletedExceptionally() || paying || settlement != null)
            throw new IllegalStateException("Anchor payment unavailable");
        paying = true;
    }

    public CompletableFuture<Void> anchorPaid() {
        if (!paying || paid || settlement != null) throw new IllegalStateException("Unexpected payment");
        paid = true;
        anchor = anchor.thenRunAsync(() -> {
            try {
                save.anchorPaid();
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        }, io);
        return anchor;
    }

    /** Before placement, only after the admission and live binding checks. */
    public boolean load(ServerPlayer bot) {
        var data = admission.getNow(null);
        var tag = data.tag();
        var problems = new ProblemReporter.Collector();
        bot.load(TagValueInput.create(problems, bot.registryAccess(), tag));
        if (WorldApi.hasProblems(problems) || !CarpetBody.matches(bot, binding)
                || !CompanionModes.playable(bot.gameMode()) || !bot.isAlive()
                || bot.gameMode().getId() != tag.getIntOr("playerGameType", -1)
                || bot.getHealth() != tag.getFloatOr("Health", -1)
                || bot.getFoodData().getFoodLevel() != tag.getIntOr("foodLevel", -1)
                || BodySave.position(tag).filter(bot.position()::equals).isEmpty())
            throw new IllegalStateException("Cannot restore player");
        return data.respawn();
    }

    public void onJoin(ServerPlayer bot, boolean respawn) {
        if (player != null || settlement != null || !CarpetBody.matches(bot, binding)
                || intent && (!paid || !anchor.isDone() || anchor.isCompletedExceptionally())
                || admission.getNow(null).respawn() != respawn)
            throw new IllegalStateException("Invalid placement");
        var claim = admission.getNow(null);
        save.placed(claim);
        if (TRACE_TIMING && respawn)
            timing = new Timing(claim.death().order(), verifiedAt, selectedAt, System.nanoTime());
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

    boolean paymentUnresolved() { return paying && player == null; }
    boolean livingLogout() { return removed && !died(); }

    static SurvivalRestore dying(ServerPlayer bot) {
        var state = LIVE.get(bot);
        return state != null && state.died() && !state.removing ? state : null;
    }

    Binding binding() { return binding; }
    BodySave.Death registerDeath(long order) {
        if (deathOrder == 0) deathOrder = order;
        return new BodySave.Death(save.nonce(), hardcore ? BodySave.Mode.HARDCORE : BodySave.Mode.AUTO, deathOrder);
    }

    public static void onDeath(ServerPlayer bot) {
        var state = LIVE.get(bot);
        if (state != null && !state.removing && !state.died()) {
            state.expected = null;
            state.keepOnDeath = bot.level().getGameRules().get(GameRules.KEEP_INVENTORY);
            state.hardcore = bot.level().getServer().isHardcore();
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
                || !CompanionModes.playable(bot.gameMode()) || !(bot.getHealth() > 0)
                || bot.gameMode().getId() != tag.getIntOr("playerGameType", -1)
                || state.keepOnDeath == null && !bot.isAlive()
                || Boolean.FALSE.equals(state.keepOnDeath) && !bot.getInventory().isEmpty()) return;
        if (state.keepOnDeath != null) {
            tag.putBoolean(BodySave.KEEP_RULE, state.keepOnDeath);
            tag.putBoolean(BodySave.HARDCORE, state.hardcore);
            tag.putLong(BodySave.DEATH_ORDER, state.deathOrder);
        }
        state.save.stamp(tag, state.keepOnDeath != null);
        state.expected = tag.copy();
    }

    public static void onRemoved(ServerPlayer bot) {
        var state = LIVE.remove(bot);
        if (state == null || state.expected == null
                || bot.level().getServer().getPlayerList().getPlayer(bot.getUUID()) != null
                || bot.level().getEntityInAnyDimension(bot.getUUID()) != null) return;
        state.removed = true;
    }

    // No verified removal means the claim stays ACTIVE. A never-placed body can release its own claim.
    CompletableFuture<Void> finish() {
        return finish(null);
    }

    CompletableFuture<Void> finish(BodySave.Publication publication) {
        if (settlement != null) return settlement;
        if (removed) {
            var tag = expected;
            expected = null;
            var journal = save;
            boolean dead = died();
            settlement = reportFailure(anchor.thenRunAsync(() -> {
                try {
                    journal.confirm(tag, dead, publication);
                } catch (IOException ex) {
                    throw new UncheckedIOException(ex);
                }
            }), "Could not verify companion logout against saved player data.");
        } else if (player != null || paying) {
            if (player != null) LIVE.remove(player);
            String diagnostic = paymentUnresolved() ? "Unresolved respawn anchor payment."
                    : "Missing or invalid companion logout evidence.";
            settlement = reportFailure(anchor.thenCompose(ignored ->
                    CompletableFuture.failedFuture(new IllegalStateException(diagnostic))), diagnostic);
        } else {
            var journal = save;
            var claim = publication == null ? admission.handle((data, failure) -> data) : admission;
            settlement = reportFailure(claim.thenCombineAsync(anchor, (data, ignored) -> {
                if (data != null) {
                    try {
                        journal.cancel(data, publication);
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
