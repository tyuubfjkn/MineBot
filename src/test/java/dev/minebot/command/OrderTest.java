package dev.minebot.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.tree.ArgumentCommandNode;
import dev.minebot.bot.BotId;
import dev.minebot.bot.BotRegistry;
import dev.minebot.bot.ProfileStore;
import dev.minebot.command.CommandMenu.ModelAccess;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.function.Predicate;
import net.minecraft.commands.CommandSourceStack;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class OrderTest {
    private static final ModelAccess NO_MODEL = new ModelAccess(false, false);
    private static final List<String> CONTEXT = List.of("status", "show", "compact", "clear", "limit", "transfer", "confirm");

    @Test void contextIsOneOperationWithTalkSelectorsAndNoFlatAliases() {
        assertEquals(1, Order.OPERATIONS.stream().filter("context"::equals).count());
        assertEquals(Order.OPERATIONS.size(), Order.OPERATIONS.stream().distinct().count());
        for (var setting : CONTEXT) {
            for (var names : List.of("Atlas", "all", "stop,三月", "Atlas，Nova")) {
                String value = setting.equals("limit") ? "65536" : "";
                String tail = "context  " + setting + " " + names + " " + value;
                var talk = Order.parse("talk " + names + " hello");
                var order = Order.parse(tail);
                assertEquals(new Order("context", talk.selector(), setting, value), order);
                assertEquals(Order.Syntax.CURRENT, order.syntax(tail));
                assertFalse(order.stopping());
            }
            assertThrows(IllegalArgumentException.class, () -> Order.parse("context " + setting));
            assertThrows(IllegalArgumentException.class, () -> Order.parse("context " + setting + " Atlas SECRET"));
        }
        assertEquals("status", Order.parse("status Atlas").operation());
        assertEquals("confirm", Order.parse("confirm Atlas").operation());
        assertEquals("limit", Order.parse("admin limit Atlas 1").operation());
        for (var tail : List.of("context", "context talk Atlas hi", "context clear all,Atlas",
                "context show @p", "context status Atlas,,Nova", "context limit Atlas", "context limit 8192 Atlas",
                "context limit Atlas 8192 extra", "context status all 2", "admin context limit Atlas 8192",
                "admin limit Atlas 8192", "config context show Atlas", "limit Atlas 65536", "show Atlas",
                "compact Atlas", "clear Atlas", "transfer Atlas", "help context limit"))
            assertThrows(IllegalArgumentException.class, () -> Order.parse(tail), tail);
    }

    @Test void contextLimitUsesTheSameInclusiveBoundsInOrdersAndTheCommandTree() {
        var dispatcher = new CommandDispatcher<CommandSourceStack>();
        MineBotCommand.register(dispatcher);
        String prefix = "context limit Atlas ";
        // Current Minecraft needs a live ParseContext to parse the target. Exercise the actual
        // registered integer node here and leave full packet parsing to CommandProbe.
        var count = assertInstanceOf(ArgumentCommandNode.class,
                dispatcher.findNode(List.of("minebot", "context", "limit", "target", "count")));
        assertNotNull(count.getCommand());
        for (var n : List.of("8192", "32768", "65536")) {
            assertEquals(new Order("context", "Atlas", "limit", n), Order.parse(prefix + n));
            assertTrue(count.isValidInput(n), n);
        }
        for (var n : List.of("8191", "65537", "999999999999", "0", "+8192", "8192.0", "reset")) {
            assertThrows(IllegalArgumentException.class, () -> Order.parse(prefix + n), n);
            assertFalse(count.isValidInput(n), n);
        }
        assertThrows(IllegalArgumentException.class, () -> Order.parse(prefix + "08192"));
    }

    @Test void contextHelpShowsOnlyGroupedEnglishForms() {
        var menu = new CommandMenu(List.of("context", "help"), false, true);
        assertEquals("context", Order.parse("help context").value());
        String help = menu.help("context");
        for (var setting : CONTEXT) {
            String syntax = "/minebot context " + setting + " <target>" + (setting.equals("limit") ? " <8192..65536>" : "");
            assertTrue(help.contains(syntax), syntax);
            assertTrue(menu.help("").contains(syntax), syntax);
            assertTrue(menu.syntaxError("context").contains(syntax), syntax);
        }
        assertFalse(help.contains("当前不可用"));
        assertFalse(help.contains("/minebot admin"));
        assertFalse(menu.help("limit").contains("/minebot context"));
        assertFalse(menu.help("status").contains("/minebot context"));
        assertFalse(menu.help("confirm").contains("/minebot context"));
    }

    @Test void contextNeedsAnActiveOwnedUnfrozenCompanionButNoModelOrDimension(@TempDir Path world) throws IOException {
        UUID owner = UUID.randomUUID(), other = UUID.randomUUID();
        var file = Files.writeString(world.resolve("bots.json"), """
                {"bots":[],"creators":["%s","%s"],"limitAdministrators":["%s"]}
                """.formatted(owner, other, other));
        try (var store = ProfileStore.open(world)) {
            var registry = BotRegistry.load(file, "fixture", store, (b, name) -> BotRegistry.Verdict.VERIFIED);
            var atlas = registry.create(owner, "Atlas").toCompletableFuture().join();
            var admin = menu(registry, other, false, false, NO_MODEL, id -> true);
            assertFalse(admin.groups().contains("context"));
            assertTrue(admin.children("context").isEmpty());
            assertTrue(admin.help("context").contains("当前不可用"));
            registry.create(other, "Nova").toCompletableFuture().join();
            String mixed = Order.parse("context clear Atlas,Nova").selector();
            for (var caller : List.of(owner, other))
                assertThrows(IllegalArgumentException.class, () -> registry.resolve(caller, mixed));
            var remote = CommandMenu.forPlayer(registry, owner, false, false, false, NO_MODEL,
                    atlas::equals, id -> false);
            assertTrue(remote.groups().contains("context"));
            assertEquals(CONTEXT, remote.children("context"));
            assertFalse(remote.operations().contains("limit"));
            assertFalse(menu(registry, owner, false, false, NO_MODEL, id -> false).groups().contains("context"));
            registry.setLimit(owner, 0).toCompletableFuture().join();
            assertTrue(registry.frozen(owner, atlas));
            assertFalse(menu(registry, owner, false, false, NO_MODEL, atlas::equals).groups().contains("context"));
        }
    }

    @Test void groupedAndFlatCommandsReachExactlyTheSameLeaf() {
        assertEquals("stop", Order.parse("command follow stop").selector());
        for (String group : List.of("command", "bot", "config", "admin")) {
            var samples = switch (group) {
                case "command" -> List.of("follow stop", "wait bot", "return Nova,stop", "retreat all",
                        "mine help iron 8", "deliver Nova", "bridge command 5", "confirm config", "resume admin", "stop all");
                case "bot" -> List.of("join MineBot", "leave all", "create stop", "status all 2",
                        "rename MineBot stop", "resetname Nova", "skin set stop Alex");
                case "config" -> List.of("work confirm", "model limit 1000", "model setup");
                default -> List.of("limit Alex 0", "limit Alex 255", "limit Alex reset", "limit Alex", "limit");
            };
            assertEquals(group, Order.parse("help " + group).value());
            for (var sample : samples) {
                var expected = Order.parse(sample);
                assertEquals(expected, Order.parse(group + "   " + sample), sample);
                for (var wrong : List.of("command", "bot", "config", "admin")) {
                    if (!wrong.equals(group)) assertThrows(IllegalArgumentException.class,
                            () -> Order.parse(wrong + " " + sample), wrong + " " + sample);
                }
            }
        }
    }

    @Test void explicitTalkPreservesTheBodyEvenWhenItLooksLikeAnOrder() {
        String body = "command   follow  {stop}  好吗？  ";
        assertEquals(new Order("talk", "command,bot", "", body), Order.parse("talk command,bot " + body));
    }

    @Test void invalidGroupsNeverFallBackToTalkOrEchoArguments() {
        for (var tail : List.of("command", "bot", "config", "admin", "bot talk Nova SECRET",
                "command talk Nova SECRET", "command command follow stop", "bot status all 0",
                "command follow @p", "admin limit Alex 256", "bot create all", "config model setup SECRET",
                "config model setup token=SECRET", "talk Nova Bearer SECRET", "talk Nova api_key SECRET",
                "talk Nova 密钥：SECRET", "talk Nova " + "a".repeat(4097), "help bot follow")) {
            var failure = assertThrows(IllegalArgumentException.class, () -> Order.parse(tail), tail);
            assertTrue(failure.getMessage().contains("/minebot "), tail);
            assertFalse(failure.getMessage().contains("SECRET"), tail);
        }
    }

    @Test void stopKeepsEveryTargetWithADifferentRegistrationKey() {
        for (String verb : List.of("stop ", "leave ")) {
            var tin = Order.parse(verb + "Tin");
            assertSame(tin, tin.withoutRegistration("Tın"));
            assertEquals("Tin", Order.parse(verb + "Tin,Tın").withoutRegistration("Tın").selector());
            assertEquals("Tın", Order.parse(verb + "Tin,Tın").withoutRegistration("ＴＩＮ").selector());
            assertEquals("", tin.withoutRegistration("ＴＩＮ").selector());
        }
    }

    @Test void stopResolvesTheSameActorBeforeAndAfterTheOtherRegistration(@TempDir Path world) throws IOException {
        var owner = UUID.randomUUID();
        var file = Files.writeString(world.resolve("bots.json"), """
                {"bots":[],"creators":["%s"]}
                """.formatted(owner));
        try (var store = ProfileStore.open(world)) {
            var registry = BotRegistry.load(file, "fixture", store, (b, name) -> BotRegistry.Verdict.VERIFIED);
            registry.setLimit(owner, 2).toCompletableFuture().join();
            var tin = registry.create(owner, "Tin").toCompletableFuture().join();
            var stop = Order.parse("stop Tin");
            assertEquals(List.of(tin), registry.resolve(owner, stop.withoutRegistration("Tın").selector()));
            var other = registry.create(owner, "Tın").toCompletableFuture().join();
            assertEquals(List.of(tin), registry.resolve(owner, stop.selector()));
            assertEquals(List.of(other), registry.resolve(owner, "Tın"));
        }
    }

    @Test void retiredRootAndOperationPlaceholderAreGone() {
        var dispatcher = new CommandDispatcher<CommandSourceStack>();
        MineBotCommand.register(dispatcher);
        assertNull(dispatcher.getRoot().getChild("ai"));
        assertNull(dispatcher.getRoot().getChild("minebot").getChild("operation"));
    }

    @Test void localTreeCompletesEveryGroupAndActionWithoutAPlayer() {
        var dispatcher = new CommandDispatcher<CommandSourceStack>();
        MineBotCommand.register(dispatcher);
        for (var prefix : List.of("minebot ", "minebot command ", "minebot bot ", "minebot config model ",
                "minebot context ", "minebot help ")) {
            var expected = switch (prefix) {
                case "minebot " -> List.of("talk", "command", "bot", "config", "admin", "help", "stop", "context");
                case "minebot help " -> List.of("context");
                case "minebot context " -> CONTEXT;
                case "minebot command " -> List.of("follow", "wait", "return", "retreat", "mine", "deliver",
                        "bridge", "confirm", "resume", "stop");
                case "minebot bot " -> List.of("create", "join", "leave", "status", "rename", "resetname", "skin");
                default -> List.of("setup", "status", "test", "interval", "limit", "off");
            };
            var suggestions = dispatcher.getCompletionSuggestions(dispatcher.parse(prefix, null)).join();
            assertTrue(suggestions.getList().stream().map(item -> item.getText()).toList().containsAll(expected), prefix);
        }
    }

    @Test void emptyRosterStillGetsCompleteChineseReference() {
        var menu = new CommandMenu(List.of("status", "help"), false, false);
        var help = menu.help("");
        assertTrue(help.startsWith("/minebot stop all"));
        for (var syntax : List.of("command mine", "command resume", "bot status all", "bot skin set",
                "config model test", "config work confirm", "admin limit", "help", "talk")) {
            assertTrue(help.contains("/minebot " + syntax), syntax);
            assertTrue(menu.help(syntax.split(" ")[0]).contains("/minebot " + syntax), syntax);
        }
        assertTrue(menu.help("admin").contains("管理员"));
        assertTrue(menu.help("command").contains("生存"));
        assertTrue(menu.help("talk").contains("计费"));
    }

    private static CommandMenu menu(BotRegistry registry, UUID owner, boolean local, boolean pending,
                                    ModelAccess model, Predicate<BotId> online) {
        return CommandMenu.forPlayer(registry, owner, local, local || registry.limitAdministrator(owner),
                pending, model, online, id -> true);
    }

    @Test void helpOnlySuggestsTheDefaultJoinForAnEligibleEmptyLocalRoster(@TempDir Path world) throws IOException {
        var owner = UUID.randomUUID();
        var file = Files.writeString(world.resolve("bots.json"), """
                {"bots":[],"creators":["%s"]}
                """.formatted(owner));
        try (var store = ProfileStore.open(world)) {
            var registry = BotRegistry.load(file, "fixture", store, (b, name) -> BotRegistry.Verdict.VERIFIED);
            var first = menu(registry, owner, true, false, NO_MODEL, id -> false);
            assertTrue(first.help("").contains("/minebot bot join MineBot"));
            assertTrue(first.help("bot").contains("/minebot bot join MineBot"));
            assertTrue(menu(registry, owner, true, true, NO_MODEL, id -> false)
                    .help("").contains("/minebot bot status"));
            registry.create(owner, "Atlas").toCompletableFuture().join();
            for (boolean local : List.of(true, false)) {
                var existing = menu(registry, owner, local, false, NO_MODEL, id -> false);
                assertFalse(existing.help("").contains("/minebot bot join MineBot"), existing.help(""));
                assertTrue(existing.help("").contains("/minebot bot status"));
                assertTrue(existing.help("bot").contains("/minebot bot join <target"));
                assertFalse(existing.help("bot").contains("/minebot bot join MineBot"));
                assertFalse(existing.syntaxError("join").contains("/minebot bot join MineBot"));
            }
        }
    }

    @Test void acceptingTheFirstJoinMayHideItFromTabButMustStillExplainItsReplacement() {
        var registering = menu(null, UUID.randomUUID(), true, true, NO_MODEL, id -> false);
        assertFalse(registering.children("bot").contains("join"));
        assertTrue(registering.syntaxError("join").contains("/minebot bot join"));
        assertTrue(registering.usage("join").contains("/minebot bot join <target>"));
        assertTrue(registering.usage("create").contains("/minebot bot create"));
        for (String tail : List.of("stop all", "command stop all", "talk bot hello", "help bot", "bot status"))
            assertEquals(Order.Syntax.CURRENT, Order.parse(tail).syntax(tail));
        for (String tail : List.of("join MineBot", "help join", "stop Nova", "limit", "resume Nova"))
            assertEquals(Order.Syntax.FLAT, Order.parse(tail).syntax(tail));
    }

    @Test void dedicatedSuggestionsRespectCreationRightsAndLiveLimits(@TempDir Path world) throws IOException {
        UUID creator = UUID.randomUUID(), visitor = UUID.randomUUID();
        var file = Files.writeString(world.resolve("bots.json"), """
                {"bots":[],"creators":["%s"],"limitAdministrators":["%s"]}
                """.formatted(creator, visitor));
        try (var store = ProfileStore.open(world)) {
            var registry = BotRegistry.load(file, "fixture", store, (b, name) -> BotRegistry.Verdict.VERIFIED);
            assertEquals(List.of("status", "limit", "help"),
                    menu(registry, visitor, false, false, NO_MODEL, id -> false).operations());
            var admin = menu(registry, visitor, false, false, NO_MODEL, id -> false);
            assertEquals(List.of("bot", "admin", "help"), admin.groups());
            assertTrue(admin.help("admin").contains("/minebot admin limit"));
            var ordinary = menu(registry, UUID.randomUUID(), false, false, NO_MODEL, id -> false);
            assertEquals(List.of("bot", "help"), ordinary.groups());
            assertEquals(List.of("status"), ordinary.children("bot"));
            assertTrue(ordinary.help("").contains("admin"));
            assertTrue(ordinary.help("bot").contains("create"));
            for (var topic : List.of("command", "admin", "limit", "talk", "model", "config"))
                assertTrue(ordinary.help(topic).contains("当前不可用"), topic);
            var before = menu(registry, creator, false, false, NO_MODEL, id -> false).operations();
            assertTrue(before.contains("create"));
            assertFalse(before.contains("join"));
            var pending = menu(registry, creator, false, true, NO_MODEL, id -> false).operations();
            assertFalse(pending.contains("create"));
            assertTrue(pending.containsAll(List.of("stop", "leave")));
            registry.setLimit(creator, 0).toCompletableFuture().join();
            assertFalse(menu(registry, creator, false, false, NO_MODEL, id -> false).operations()
                    .contains("create"));
        }
    }

    @Test void modelStatusAndTalkSuggestionsHaveIndependentPermissions(@TempDir Path world) throws IOException {
        var owner = UUID.randomUUID();
        var file = Files.writeString(world.resolve("bots.json"), """
                {"bots":[],"creators":["%s"]}
                """.formatted(owner));
        try (var store = ProfileStore.open(world)) {
            var registry = BotRegistry.load(file, "fixture", store, (b, name) -> BotRegistry.Verdict.VERIFIED);
            var bot = registry.create(owner, "Tin").toCompletableFuture().join();
            var remote = CommandMenu.forPlayer(registry, owner, false, false, false,
                    new ModelAccess(true, false), bot::equals, id -> false);
            assertEquals(List.of("wait", "stop"), remote.children("command"));
            assertTrue(remote.help("command").contains("follow"));
            assertTrue(remote.help("config").contains("/minebot config model status"));
            for (String hidden : List.of("setup", "off", "test", "confirm", "preview"))
                assertTrue(remote.help("config").contains(hidden), hidden);
            var viewer = menu(registry, owner, false, false,
                    new ModelAccess(true, false), bot::equals).operations();
            assertTrue(viewer.containsAll(List.of("model", "follow")));
            assertTrue(viewer.contains("talk"), "A local stop needs no model permission");
            var user = menu(registry, owner, false, false,
                    new ModelAccess(false, true), bot::equals).operations();
            assertTrue(user.contains("talk"));
            assertFalse(user.contains("model"), "Model use does not grant status access");
            var denied = menu(registry, owner, false, false, NO_MODEL, bot::equals).operations();
            assertTrue(denied.contains("talk"), "Allow stopping an owned companion even without a provider");
            assertFalse(menu(registry, UUID.randomUUID(), false, false, NO_MODEL, bot::equals)
                    .operations().contains("talk"), "The caller does not own this companion");
            assertFalse(denied.contains("model"));
            var offline = menu(registry, owner, false, false,
                    new ModelAccess(true, true), id -> false).operations();
            assertFalse(offline.contains("talk"));
            var host = menu(registry, owner, true, false, NO_MODEL, bot::equals).operations();
            assertTrue(host.containsAll(List.of("model", "talk")));
        }
    }

    @Test void onlyStopOrLeaveCanCancelAnUnpublishedRegistration() {
        var stop = Order.parse("stop Atlas,NOVA,nova");
        assertEquals("Atlas", stop.withoutRegistration("Nova").selector());
        assertEquals("", Order.parse("leave Nova").withoutRegistration("nova").selector());
        assertSame(stop, stop.withoutRegistration("Another"));
        assertSame(stop, stop.withoutRegistration(null));
        for (var sample : List.of("status all", "talk Nova please stop", "stop all", "follow Nova")) {
            var order = Order.parse(sample);
            assertSame(order, order.withoutRegistration("Nova"));
        }
    }

    @Test void grammarIsOperationFirstAndTalkIsVerbatim() {
        var order = Order.parse("follow stop");
        assertEquals("follow", order.operation());
        assertEquals("stop", order.selector());
        var talk = Order.parse("talk Atlas,Nova 好吗？  follow {me} please");
        assertEquals("好吗？  follow {me} please", talk.value());
        assertEquals("Atlas,Nova", talk.selector());
        assertFalse(talk.toString().contains("please"));
        assertEquals("help", Order.parse("").operation());
        assertEquals("all", Order.parse("status").selector());
        assertEquals("2", Order.parse("status all 2").value());
        assertEquals("status", Order.parse("help status").value());
        assertEquals("Frostfox", Order.parse("skin set Atlas Frostfox").value());
        assertEquals("Atlas", Order.parse("skin status Atlas").selector());
        assertEquals("list", Order.parse("skin list").setting());
        assertEquals("", Order.parse("limit").selector());
        for (String name : List.of("stop", "Atlas", "三月", "MB-Scout")) {
            assertEquals(name, Order.parse("create " + name).selector());
            assertEquals(name, Order.parse("talk " + name + " hello").selector());
        }
    }

    @Test void typosSelectorsAndIncompleteOrAmbiguousOrdersNeverBecomePaidWork() {
        for (String bad : List.of("Atlas talk hello", "follow", "talk Nova", "talk Atlas    ", "talk @p hi",
                "talk all,Nova hi", "stop @a", "stop @e[type=player]", "follow Atlas,,Nova", "follow all now",
                "status 123 2", "status all 0", "status all 99999999999999", "confirm all", "resume Atlas,Nova",
                "create all", "create Atlas,Nova", "rename all Nova", "resetname all", "skin set all Steve",
                "skin Atlas list", "skin set Atlas", "skin list extra", "mine Nova iron 0", "mine Atlas gold 1",
                "bridge Nova 6", "mine all iron 9", "mine all iron 01", "deliver all now", "work on",
                "model setup SECRET", "model test key", "limit @p 3", "limit 12year-old 1", "limit Alice +1",
                "talk Atlas hi\nstop all", "talk Atlas bad\ud800", "help unknown", "follow Atlas，all")) {
            var error = assertThrows(IllegalArgumentException.class, () -> Order.parse(bad), bad);
            assertFalse(error.getMessage().contains("SECRET"));
        }
    }

    @Test void hardLimitsAreStrictAndIndependent() {
        for (String good : List.of("limit Alex 0", "limit Alex 255", "limit Alex reset", "limit Alex",
                "limit 833fb764-7197-4205-a606-cd221191dae5 2", "model limit 1", "model limit 1000",
                "model interval 5", "model interval 60", "work preview", "work confirm", "work off",
                "work status", "model setup", "model test", "model status", "model off")) {
            assertDoesNotThrow(() -> Order.parse(good), good);
        }
        for (String bad : List.of("limit Alex 256", "limit Alex -1", "limit Alex 2.0", "limit Alex 4294967296",
                "limit Alex other", "limit Alex 255 0", "model limit 0", "model limit 1001", "model interval 4",
                "model interval 61", "model interval -5", "model interval 9999999999999999")) {
            assertThrows(IllegalArgumentException.class, () -> Order.parse(bad), bad);
        }
    }

    @Test void oldEnvelopesNeverBecomePaidTalk() {
        for (String old : List.of("Nova {follow}", "Nova {mine iron 2}", "Nova {Please follow me.}",
                "ai Nova {talk buy supplies}", "Nova {你好吗？}"))
            assertThrows(IllegalArgumentException.class, () -> Order.parse(old));
    }
}
