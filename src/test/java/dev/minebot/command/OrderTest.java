package dev.minebot.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.tree.ArgumentCommandNode;
import dev.minebot.bot.BotRegistry;
import dev.minebot.bot.ProfileStore;
import dev.minebot.command.MineBotCommand.ModelAccess;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import net.minecraft.commands.CommandSourceStack;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class OrderTest {
    private static final ModelAccess NO_MODEL = new ModelAccess(false, false);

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

    @Test void firstLevelTabIsNotAnUnconditionalLiteralList() {
        var dispatcher = new CommandDispatcher<CommandSourceStack>();
        MineBotCommand.register(dispatcher);
        var root = dispatcher.getRoot().getChild("minebot");
        assertNull(root.getChild("create"));
        assertTrue(root.getChildren().stream().anyMatch(node ->
                node instanceof ArgumentCommandNode<?, ?> arg
                        && arg.getCustomSuggestions() != null));
    }

    @Test void dedicatedSuggestionsRespectCreationRightsAndLiveLimits(@TempDir Path world) throws IOException {
        UUID creator = UUID.randomUUID(), visitor = UUID.randomUUID();
        var file = Files.writeString(world.resolve("bots.json"), """
                {"bots":[],"creators":["%s"],"limitAdministrators":["%s"]}
                """.formatted(creator, visitor));
        try (var store = ProfileStore.open(world)) {
            var registry = BotRegistry.load(file, "fixture", store, (b, name) -> BotRegistry.Verdict.VERIFIED);
            assertEquals(List.of("help", "status", "limit"),
                    MineBotCommand.operations(registry, visitor, false, false, NO_MODEL, id -> false));
            var before = MineBotCommand.operations(registry, creator, false, false, NO_MODEL, id -> false);
            assertTrue(before.contains("create"));
            assertFalse(before.contains("join"));
            var pending = MineBotCommand.operations(registry, creator, false, true, NO_MODEL, id -> false);
            assertFalse(pending.contains("create"));
            assertTrue(pending.containsAll(List.of("stop", "leave")));
            registry.setLimit(creator, 0).toCompletableFuture().join();
            assertFalse(MineBotCommand.operations(registry, creator, false, false, NO_MODEL, id -> false)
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
            var viewer = MineBotCommand.operations(registry, owner, false, false,
                    new ModelAccess(true, false), bot::equals);
            assertTrue(viewer.containsAll(List.of("model", "follow")));
            assertFalse(viewer.contains("talk"), "Viewing status does not grant model use");
            var user = MineBotCommand.operations(registry, owner, false, false,
                    new ModelAccess(false, true), bot::equals);
            assertTrue(user.contains("talk"));
            assertFalse(user.contains("model"), "Model use does not grant status access");
            var denied = MineBotCommand.operations(registry, owner, false, false, NO_MODEL, bot::equals);
            assertFalse(denied.contains("talk"));
            assertFalse(denied.contains("model"));
            var offline = MineBotCommand.operations(registry, owner, false, false,
                    new ModelAccess(true, true), id -> false);
            assertFalse(offline.contains("talk"));
            var host = MineBotCommand.operations(registry, owner, true, false, NO_MODEL, bot::equals);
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

    @Test void legacyFixedVerbsMigrateWhileSentencesOnlyProduceAnExample() {
        assertEquals(Order.parse("follow stop"), Order.legacy("stop {follow}"));
        assertEquals(Order.parse("mine Nova iron 2"), Order.legacy("Nova {mine iron 2}"));
        assertEquals(Order.parse("skin set Nova Alex"), Order.legacy("Nova {skin set Alex}"));
        for (String old : List.of("Nova {follow me}", "Nova {Please follow me.}", "Nova {talk buy supplies}",
                "Nova {stop all}", "Nova {你好吗？}")) {
            var advice = assertThrows(IllegalArgumentException.class, () -> Order.legacy(old));
            assertTrue(advice.getMessage().contains("/minebot talk Nova "), old);
        }
    }
}
