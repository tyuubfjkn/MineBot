package dev.minebot.task;

import dev.minebot.bot.BotId;
import dev.minebot.bot.ContextStore;
import dev.minebot.bot.ContextStore.Entry;
import dev.minebot.bot.ContextStore.Key;
import dev.minebot.model.AgentTransport;
import dev.minebot.model.ContextBudget;
import dev.minebot.model.WorldSummary.Exchange;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.LongSupplier;

/** Game-thread only. The worker gets immutable snapshots, never a mutable log or an entity. */
final class ConversationLog {
    // A provider-free preference for the window size carries no text across endpoints.
    private static final String SETTINGS = "f".repeat(64);
    private static final int MAX_SCOPES = 512;
    private static final int MAX_TOTAL = 2_000_000;
    private final ContextStore store;
    private final LongSupplier clock;
    private String previous = "", destination = "";
    private Transfer transfer;
    private final Map<Key, Window> windows = new LinkedHashMap<>(16, .75f, true);
    private int total;

    record View(int limit, int used, int room, List<Exchange> history, List<String> notes) {}
    private record Turn(Exchange exchange, int cost) {}
    private record Transfer(Key source, Key target, Entry offered, Entry original, long created) {}

    private static final class Window {
        final Deque<Turn> recent = new ArrayDeque<>();
        final Deque<String> topics = new ArrayDeque<>();
        int used;
    }

    ConversationLog(ContextStore store) { this(store, System::nanoTime); }

    ConversationLog(ContextStore store, LongSupplier clock) {
        this.store = Objects.requireNonNull(store);
        this.clock = clock;
    }

    static Key key(AgentTransport transport, UUID owner, Set<BotId> targets) {
        var name = transport.contextKey();
        return new Key(name.isEmpty() ? SETTINGS : name, owner, targets);
    }

    private static Key settings(Key key) { return new Key(SETTINGS, key.owner(), key.targets()); }

    int limit(Key key) { return store.get(settings(key)).limit(); }

    private Entry entry(Key key) {
        // Only the roster limit crosses providers. Ignore any text in a forged settings row.
        int limit = limit(key);
        if (key.endpoint().equals(SETTINGS)) return new Entry(limit, List.of());
        var value = store.get(key);
        return limit == value.limit() ? value : new Entry(limit, value.notes());
    }

    private Window window(Key key) {
        var window = windows.computeIfAbsent(key, ignored -> new Window());
        while (windows.size() > MAX_SCOPES || total > MAX_TOTAL && windows.size() > 1) {
            var oldest = windows.keySet().iterator().next();
            total -= windows.remove(oldest).used;
        }
        return window;
    }

    static int cost(Exchange exchange) {
        // No JSON serialization on the server thread. The final wire fit also counts escaping.
        return 16 + ContextBudget.estimate(exchange.player()) + ContextBudget.estimate(exchange.answer());
    }

    private static int room(Entry entry, int capacity) {
        // Shares for recent dialogue + summaries: 38K + 8K. Leave space for the live snapshot.
        int soft = Math.min(entry.limit(), capacity) * 46 / 64;
        int notes = entry.notes().stream().mapToInt(s -> 3 + ContextBudget.estimate(s)).sum();
        return Math.max(1, soft - Math.min(soft / 2, notes));
    }

    View view(Key key, int capacity) {
        Window window = window(key);
        Entry entry = entry(key);
        int room = room(entry, capacity);
        trim(window, room, false);
        var notes = new ArrayList<>(window.topics);
        notes.addAll(entry.notes());
        return new View(entry.limit(), window.used, room,
                window.recent.stream().map(Turn::exchange).toList(), List.copyOf(notes));
    }

    void add(Key key, Exchange exchange, int capacity) {
        Window window = window(key);
        int cost = cost(exchange);
        window.recent.addLast(new Turn(exchange, cost));
        window.used += cost;
        total += cost;
        String preference = TalkIntent.preference(exchange.player());
        if (!preference.isEmpty()) {
            String note = "preference: " + preference;
            if (ContextStore.validNote(note)) {
                var notes = new ArrayList<>(entry(key).notes());
                notes.remove(note);
                notes.add(note);
                save(key, notes);
            }
        }
        trim(window, room(entry(key), capacity), false);
    }

    private void trim(Window window, int room, boolean manual) {
        if (!manual && 5L * window.used < 4L * room) return;
        int target = manual ? 0 : 3 * room / 5;
        while (window.used > target && !window.recent.isEmpty()) {
            if (window.recent.size() == 1 && window.used <= room) break;
            var turn = window.recent.removeFirst();
            window.used -= turn.cost();
            total -= turn.cost();
            // Older topics remain untrusted dialogue in RAM. They are never persisted as tasks.
            var exchange = turn.exchange();
            if (exchange.player().equals("[redacted]")) continue;
            var topic = "topic: " + excerpt(exchange.player(), 48) + " → " + excerpt(exchange.answer(), 36);
            window.topics.remove(topic);
            window.topics.addLast(topic);
            while (window.topics.size() > 16) window.topics.removeFirst();
        }
    }

    private static String excerpt(String text, int size) {
        return text.codePointCount(0, text.length()) <= size
                ? text : text.substring(0, text.offsetByCodePoints(0, size)) + "…";
    }

    void compact(Key key, int capacity) {
        trim(window(key), room(entry(key), capacity), true);
    }

    void limit(Key key, int requested) {
        var next = new Entry(requested, entry(key).notes());
        store.put(settings(key), new Entry(requested, List.of()));
        if (!key.endpoint().equals(SETTINGS) && !next.notes().isEmpty()) store.put(key, next);
        trim(window(key), room(next, requested), false);
    }

    /** Only called with server-generated activity metadata, never with model text. */
    void progress(Key key, String task, String receipt) {
        var prior = entry(key);
        if (prior.notes().contains(task) && prior.notes().contains(receipt)) return;
        var notes = new ArrayList<>(prior.notes());
        notes.removeIf(n -> !n.startsWith("preference: "));
        notes.add(task);
        notes.add(receipt);
        save(key, notes);
    }

    private void save(Key key, List<String> notes) {
        int bytes = notes.stream().mapToInt(s -> s.getBytes(StandardCharsets.UTF_8).length).sum();
        while (notes.size() > ContextStore.MAX_NOTES || bytes > ContextStore.NOTE_BYTES) {
            int oldest = 0;
            while (!notes.get(oldest).startsWith("preference: ")) oldest++;
            bytes -= notes.remove(oldest).getBytes(StandardCharsets.UTF_8).length;
        }
        store.put(key, new Entry(entry(key).limit(), notes));
    }

    void clear(UUID owner, Set<BotId> targets) {
        if (transfer != null && transfer.target().owner().equals(owner)
                && transfer.target().targets().equals(targets)) transfer = null;
        store.clear(owner, targets);
        removeWindows(k -> k.owner().equals(owner) && k.targets().equals(targets));
    }

    void depart(BotId id) {
        if (transfer != null && transfer.target().targets().contains(id)) transfer = null;
        removeWindows(k -> k.targets().contains(id));
    }

    private void removeWindows(java.util.function.Predicate<Key> match) {
        windows.entrySet().removeIf(item -> {
            if (!match.test(item.getKey())) return false;
            total -= item.getValue().used;
            return true;
        });
    }

    void reset(BotId id) {
        if (transfer != null && (id == null || transfer.target().targets().contains(id))) transfer = null;
        store.reset(id);
        removeWindows(k -> id == null || k.targets().contains(id));
    }

    void endSession() {
        providerChanged("", "");
        windows.clear();
        total = 0;
    }

    void providerChanged(String before, String after) {
        transfer = null;
        previous = before.equals(after) ? "" : before;
        destination = after;
    }

    int requestTransfer(Key target) {
        transfer = null;
        if (previous.isEmpty() || previous.equals(SETTINGS) || target.endpoint().equals(SETTINGS)
                || !target.endpoint().equals(destination))
            throw new IllegalArgumentException("请先在同一次游戏中切换模型接口。");
        Key source = new Key(previous, target.owner(), target.targets());
        Entry offered = store.get(source);
        if (offered.notes().isEmpty()) throw new IllegalArgumentException("上一接口没有可转交的摘要。");
        transfer = new Transfer(source, target, offered, entry(target), clock.getAsLong());
        return offered.notes().size();
    }

    void confirmTransfer(Key target) {
        var offer = transfer;
        transfer = null;
        if (offer == null || !target.equals(offer.target())
                || clock.getAsLong() - offer.created() >= 30_000_000_000L
                || !store.get(offer.source()).equals(offer.offered())
                || !entry(target).equals(offer.original()))
            throw new IllegalArgumentException("转交请求无效或已过期，请重新申请。");
        // The destination owns its live task and any existing progress note. Never overwrite either.
        var notes = new ArrayList<>(offer.original().notes());
        boolean hasTask = notes.stream().anyMatch(n -> n.startsWith("task: "));
        for (String note : offer.offered().notes()) {
            if (hasTask && !note.startsWith("preference: ") || notes.contains(note)) continue;
            notes.add(note);
        }
        try {
            store.put(target, new Entry(offer.original().limit(), notes));
        } catch (IllegalArgumentException exceedsLimit) {
            throw new IllegalArgumentException("合并后摘要超过本地容量，原记录未改变。");
        }
    }

    List<String> manage(Key key, String operation, String argument, AgentTransport provider) {
        int capacity = provider.contextCapacity();
        List<String> lines = new ArrayList<>();
        switch (operation) {
            case "transfer" -> {
                int count = requestTransfer(key);
                if (transfer.offered().notes().stream().anyMatch(provider::sensitive)) {
                    transfer = null;
                    throw new IllegalArgumentException("摘要包含敏感信息，已取消转交。");
                }
                lines.add("Context transfer · 上一接口有 " + count + " 条偏好和任务摘要。"
                        + "偏好可能保留你在“记住”后写的原话，包括 show 未显示的部分。"
                        + "确认后，这些记录可能随后续请求发给新接口。不转交对话记录或权限，也不覆盖当前任务。"
                        + "如同意，请在 30 秒内用 /minebot context confirm <target> 确认。");
            }
            case "confirm" -> {
                confirmTransfer(key);
                lines.add("Context transferred · 已合并可用摘要，未启动任务。");
            }
            case "clear" -> {
                clear(key.owner(), key.targets());
                lines.add("Context cleared in memory · 已清空这个名单在内存中的上下文和容量设置。");
                lines.add("用 /minebot context status <target> 查看保存状态。");
            }
            case "compact" -> {
                compact(key, capacity);
                lines.add("Context compacted · 已整理较早的对话。");
            }
            case "limit" -> {
                if (!argument.matches("[1-9][0-9]{3,4}"))
                    throw new IllegalArgumentException("Context limit must be 8192–65536.");
                int limit = Integer.parseInt(argument);
                if (limit < ContextStore.MIN_LIMIT || limit > ContextStore.DEFAULT_LIMIT)
                    throw new IllegalArgumentException("Context limit must be 8192–65536.");
                limit(key, limit);
                lines.add("Context limit " + limit + " · 有效上限 " + Math.min(limit, capacity));
            }
            case "status" -> {
                View state = view(key, capacity);
                lines.add("Context limit " + state.limit() + " · 有效上限 " + Math.min(state.limit(), capacity)
                        + " · 近期对话约 " + state.used() + " / " + state.room() + " tokens · "
                        + state.history().size() + " 轮 · 摘要 " + state.notes().size() + " 条");
            }
            case "show" -> {
                View state = view(key, capacity);
                lines.add("Context summary · 最近的摘要和对话");
                state.notes().stream().skip(Math.max(0, state.notes().size() - 5)).forEach(s ->
                        lines.add(safe(s, provider)));
                state.history().stream().skip(Math.max(0, state.history().size() - 3)).forEach(turn ->
                        lines.add("你 · " + safe(turn.player(), provider) + " | 伙伴 · " + safe(turn.answer(), provider)));
                if (lines.size() == 1) lines.add("没有可显示的记录。");
            }
            default -> throw new IllegalArgumentException("Unknown context operation.");
        }
        var persistence = store.persistence();
        if (operation.equals("clear") || operation.equals("status") || persistence == ContextStore.Persistence.FAILED)
            lines.add(switch (persistence) {
                case MEMORY_ONLY -> "仅内存模式，不写入磁盘。";
                case PENDING -> "磁盘更新中，尚未确认保存。";
                case SYNCED -> "磁盘已同步。";
                case FAILED -> "存档记忆不可用。磁盘更新失败，重启后旧记录可能恢复。更改仅本次会话生效。";
            });
        return List.copyOf(lines);
    }

    private static String safe(String text, AgentTransport provider) {
        return provider.sensitive(text) ? "[redacted]" : excerpt(text, 96);
    }
}
