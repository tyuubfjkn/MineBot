package dev.minebot.command;

import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class OrderTest {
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
