package dev.minebot.world;

import dev.minebot.bot.SessionManager;
import dev.minebot.task.Ticket;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.ArrayList;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/** Server-thread only. Positions and the original sight line never enter model requests. */
public final class TargetLock implements AutoCloseable {
    record Obstruction(String reason, Map<UUID, String> warnings) {}
    private static final Obstruction OBSTRUCTED =
            new Obstruction("the original target was obstructed", Map.of());
    private final SessionManager sessions;
    private final Ticket issued;
    private final ServerLevel level;
    private final Map<BlockPos, Long> generations = new LinkedHashMap<>();
    private List<BlockPos> positions = List.of();
    private boolean bridge;
    private boolean bridgeOccupiedAtIssue;
    private final Map<BlockPos, Observation.Risk> miningRisksAtIssue = new LinkedHashMap<>();
    private int requested;
    private Vec3 rayStart, rayEnd;

    TargetLock(SessionManager sessions, Ticket issued, ServerLevel level) {
        this.sessions = sessions;
        this.issued = issued;
        this.level = level;
    }

    void capture(ServerPlayer owner, int limit) {
        requested = limit;
        var eye = owner.getEyePosition();
        double reach = Math.min(5, owner.blockInteractionRange());
        var end = eye.add(owner.getLookAngle().scale(reach));
        var pointed = trace(owner, eye, end);
        if (pointed == null) return;
        rayStart = eye;
        rayEnd = new AABB(pointed).clip(eye, end).orElse(eye);
        var queue = new ArrayDeque<BlockPos>();
        var seen = new HashSet<BlockPos>();
        queue.add(pointed);
        while (!queue.isEmpty() && generations.size() < limit) {
            var pos = queue.removeFirst();
            if (!seen.add(pos)) continue;
            if (!pos.equals(pointed) && !visible(owner, eye, pos, reach * reach)) continue;
            if (!sessions.workZone().permits(issued.bot(), pos)) continue;
            var state = level.getBlockState(pos);
            if (!state.is(Blocks.IRON_ORE) && !state.is(Blocks.DEEPSLATE_IRON_ORE)) continue;
            generations.put(pos, 0L);
            for (var face : Direction.values()) queue.add(pos.relative(face));
        }
        finishCapture();
    }

    /** Lock the original lip and each empty destination, even while awaiting supplies. */
    void captureBridge(ServerPlayer owner, int length) {
        bridge = true;
        requested = length;
        var eye = owner.getEyePosition();
        var end = eye.add(owner.getLookAngle().scale(Math.min(5, owner.blockInteractionRange())));
        if (!WorldWatch.loaded(level, new AABB(eye, end))) return;
        var hit = level.clip(new ClipContext(eye, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.ANY, owner));
        if (hit.getType() != HitResult.Type.BLOCK) return;
        var direction = owner.getDirection();
        for (int i = 0; i <= length; i++) {
            var pos = hit.getBlockPos().relative(direction, i).immutable();
            if (!WorldWatch.loaded(level, new AABB(pos)) || !sessions.workZone().permits(issued.bot(), pos)) {
                if (issued.revision() < 0) break;
                return;
            }
            if (issued.revision() < 0 && i > 0 && !level.getBlockState(pos).isAir()) break;
            generations.put(pos, 0L);
        }
        finishCapture();
    }

    private void finishCapture() {
        positions = List.copyOf(generations.keySet());
        if (positions.isEmpty()) return;
        var bot = sessions.requireBody(issued.bot());
        if (bridge) bridgeOccupiedAtIssue = occupied(bot, 0);
        else for (var pos : positions) {
            var risk = ActionGuard.changeRisk(bot, pos, false);
            if (!risk.warning().isEmpty()) miningRisksAtIssue.put(pos, risk);
        }
    }

    /** A detached sample can only shrink, and a replacement block never inherits its predecessor's identity. */
    public List<BlockPos> remaining(Set<BlockPos> mined, int placed) {
        if (issued.revision() >= 0 || sessions.body(issued.bot()).map(ServerPlayer::level).orElse(null) != level
                || positions.isEmpty()) return List.of();
        var available = new ArrayList<BlockPos>();
        for (int i = 0; i < positions.size(); i++) {
            var pos = positions.get(i);
            boolean complete = bridge ? i > 0 && i <= placed : mined.contains(pos);
            long changes = generations.getOrDefault(pos, -1L);
            if (changes != (complete ? 1 : 0) || !sessions.workZone().permits(issued.bot(), pos)) return List.of();
            if (bridge ? i >= placed : !complete) available.add(pos);
        }
        if (bridge && !dev.minebot.skill.Bridge.validStructure(level, positions, placed)) return List.of();
        return List.copyOf(available);
    }

    /** Copy a validated subset to an execution ticket, retaining the captured ray and exact body. */
    TargetLock bind(Ticket next, List<BlockPos> selected, Set<BlockPos> mined, int placed) {
        var available = remaining(mined, placed);
        int start = selected.isEmpty() ? -1 : available.indexOf(selected.getFirst());
        if (issued.revision() >= 0 || next.revision() <= 0 || next.session() != issued.session()
                || !next.bot().equals(issued.bot()) || !next.requestId().equals(issued.requestId())
                || start < 0 || start + selected.size() > available.size()
                || !available.subList(start, start + selected.size()).equals(selected)
                || bridge && (start != 0 || selected.size() < 2))
            throw new IllegalArgumentException("The original site changed.");
        var copy = new TargetLock(sessions, next, level);
        copy.bridge = bridge;
        copy.requested = selected.size() - (bridge ? 1 : 0);
        copy.rayStart = rayStart;
        copy.rayEnd = rayEnd;
        for (var position : selected) copy.generations.put(position, 0L);
        copy.finishCapture();
        var bot = sessions.requireBody(next.bot());
        if (copy.obstruction(bot, sessions.requireOwner(next.bot())) != null)
            throw new IllegalArgumentException("The original site is obstructed.");
        return copy;
    }

    /** Every finished cell must have exactly the single observed placement, all others zero writes. */
    public boolean validBridge(int completed) {
        var task = sessions.task(issued.bot()).orElse(null);
        if (!bridge || task == null || !task.executingTarget(issued)
                || !task.plan().getFirst().action().equals("bridge")
                || sessions.body(issued.bot()).map(ServerPlayer::level).orElse(null) != level) return false;
        for (int i = 0; i < positions.size(); i++) {
            var pos = positions.get(i);
            long expected = i > 0 && i <= completed ? 1 : 0;
            if (generations.getOrDefault(pos, -1L) != expected || !sessions.workZone().permits(issued.bot(), pos))
                return false;
        }
        return true;
    }

    private boolean visible(ServerPlayer owner, Vec3 eye, BlockPos pos, double reachSquared) {
        var center = Vec3.atCenterOf(pos);
        var toEye = eye.subtract(center);
        if (toEye.lengthSqr() <= reachSquared && pos.equals(trace(owner, eye, center))) return true;
        // A nearer ore may clip the centre ray. Sample just inside each eye-facing face (at most three).
        for (var face : Direction.values()) {
            if (toEye.dot(face.getUnitVec3()) <= 0.5) continue;
            var sample = center.relative(face, 0.499);
            if (eye.distanceToSqr(sample) <= reachSquared && pos.equals(trace(owner, eye, sample))) return true;
        }
        return false;
    }

    private BlockPos trace(ServerPlayer owner, Vec3 eye, Vec3 end) {
        if (!WorldWatch.loaded(level, new AABB(eye, end))) return null;
        var hit = level.clip(new ClipContext(eye, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.ANY, owner));
        if (hit.getType() != HitResult.Type.BLOCK) return null;
        var point = hit.getLocation();
        for (var entity : level.getEntities(owner, new AABB(eye, point).inflate(1),
                e -> e.isAlive() && !e.isSpectator() && (e instanceof ServerPlayer || e.isPickable()))) {
            var box = entity.getBoundingBox().inflate(entity.getPickRadius());
            if (box.contains(eye) || box.contains(point) || box.clip(eye, point).isPresent()) return null;
        }
        return hit.getBlockPos().immutable();
    }

    /** Pointed first. This list never expands and does not authorize an effect. */
    public List<BlockPos> positions() { return positions; }

    /** Preserve the first sample and keep watching the original ray even after the owner turns away. */
    Obstruction obstruction(ServerPlayer bot, ServerPlayer owner) {
        if (bridge) return bridgeOccupiedAtIssue || occupied(bot, 0) ? OBSTRUCTED : null;
        var risk = miningRisk(bot, 0);
        if (risk != null) return risk;
        var area = new AABB(rayStart, rayEnd).inflate(1);
        boolean blocked = !WorldWatch.loaded(level, area) || !level.getEntitiesOfClass(ServerPlayer.class, area, player -> {
            if (player == owner || player == bot || !player.isAlive() || player.isSpectator()) return false;
            var box = player.getBoundingBox().inflate(player.getPickRadius());
            return box.contains(rayStart) || box.contains(rayEnd) || box.clip(rayStart, rayEnd).isPresent();
        }).isEmpty();
        return blocked ? OBSTRUCTED : null;
    }

    /** Keep the first stop reason, but check every unfinished cell of this worker's share for recipients. */
    Obstruction miningRisk(ServerPlayer bot, int completed) {
        String reason = null;
        var warnings = new LinkedHashMap<UUID, String>();
        for (int i = completed; i < positions.size(); i++) {
            var pos = positions.get(i);
            var current = ActionGuard.changeRisk(bot, pos, false);
            var risk = current.warning().isEmpty() ? miningRisksAtIssue.get(pos) : current;
            if (risk == null) continue;
            if (reason == null) reason = risk.warning();
            for (var player : risk.threatened()) {
                // A direct spike warning takes precedence over a neighbouring block's general danger.
                if (ActionGuard.HANGING_SPIKE.equals(risk.warning())) warnings.put(player, risk.warning());
                else warnings.putIfAbsent(player, risk.warning());
            }
        }
        return reason == null ? null : new Obstruction(reason, Map.copyOf(warnings));
    }

    /** At most eight ore cells or five remaining placements. The lip is never a destination. */
    public boolean occupied(ServerPlayer bot, int completed) {
        for (int i = completed + (bridge ? 1 : 0); i < positions.size(); i++) {
            var pos = positions.get(i);
            var area = LocalSafety.workArea(pos, bridge).inflate(0.5, 0, 0.5);
            if (!WorldWatch.loaded(level, new AABB(pos))
                    || !level.getEntitiesOfClass(ServerPlayer.class, area, player ->
                            player != bot && player.isAlive() && !player.isSpectator()
                                    && LocalSafety.exposed(player, pos, bridge)).isEmpty()) return true;
        }
        return false;
    }

    /** Narrow a fresh team issuance to the assigned subset of the same independently observed vein. */
    public boolean assign(Ticket ticket, List<BlockPos> vein, int start, int end) {
        if (bridge || !issued.equals(ticket) || !positions.equals(vein)
                || start < 0 || start >= end || end > vein.size()
                || !ticket.equals(sessions.task(ticket.bot()).flatMap(slot -> slot.pending()).orElse(null))) return false;
        positions = List.copyOf(positions.subList(start, end));
        generations.keySet().retainAll(positions);
        miningRisksAtIssue.keySet().retainAll(positions);
        requested = positions.size();
        return true;
    }

    boolean matches(Ticket ticket, boolean forBridge, int count) {
        return issued.equals(ticket) && bridge == forBridge && count == requested
                && positions.stream().allMatch(pos -> generations.getOrDefault(pos, -1L) == 0L
                        && sessions.workZone().permits(ticket.bot(), pos));
    }

    /** Originality and live permission for planning and resupply, including while paused. */
    public boolean valid(BlockPos pos) {
        var task = sessions.task(issued.bot()).orElse(null);
        if (bridge || task == null || generations.getOrDefault(pos, -1L) != 0L) return false;
        if (!issued.equals(task.pending().orElse(null))
                && !(task.executingTarget(issued) && task.plan().getFirst().action().equals("mine_iron")))
            return false;
        return sessions.body(issued.bot()).map(ServerPlayer::level).orElse(null) == level
                && sessions.workZone().permits(issued.bot(), pos);
    }

    /** At an effect, also require the exact running ticket, ActionGuard.allowEffect and tool checks. */
    public boolean valid(Ticket ticket, BlockPos pos) {
        if (ticket == null || !valid(pos)) return false;
        var task = sessions.task(issued.bot()).orElse(null);
        return task != null && task.executingTarget(issued) && task.isCurrent(ticket);
    }

    void changed(ServerLevel source, BlockPos pos) {
        if (level == source) generations.computeIfPresent(pos, (key, value) -> value + 1);
    }

    void unload(ServerLevel source, ChunkPos chunk) {
        if (level != source) return;
        if (chunk != null) generations.keySet().removeIf(chunk::contains);
        if (chunk == null || generations.isEmpty()) close();
    }

    @Override public void close() {
        sessions.watch().release(issued, this);
        generations.clear();
    }
}
