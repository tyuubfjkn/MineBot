package dev.minebot.model;

import static org.junit.jupiter.api.Assertions.*;

import dev.minebot.bot.BotId;
import dev.minebot.command.Envelope;
import dev.minebot.task.Step;
import dev.minebot.world.Observation;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

class PlanCodecTest {
    private static final BotId SCOUT = new BotId(UUID.randomUUID());
    private static final Map<String, BotId> ALLOWED = Map.of("b1", SCOUT);
    private static final Observation SNAPSHOT = new Observation(Vec3.ZERO, new Vec3(20, 36, 42), 0, 0, Map.of());
    private static final String MINE = step("mine_iron", "pointed", 3);
    private static final String RETURN = step("return_to_owner", "owner", 0);
    private static final String DELIVER = step("deliver", "owner", 0);
    private static final String TRIP = "Mine three blocks from this iron vein, then come back and give me the drops.";
    private final PlanCodec codec = new PlanCodec();

    private static IntentInput input(String message) {
        return IntentInput.from(new Envelope("MineBot", message), SNAPSHOT);
    }

    private static String step(String action, String target, int count) {
        return """
                {"action":"%s","target":"%s","count":%d}""".formatted(action, target, count);
    }

    private static String plan(String... steps) {
        return """
                {"plans":{"b1":[%s]}}""".formatted(String.join(",", steps));
    }

    @Test void rejectScopeExpansion() {
        var actions = new ArrayList<Step>();
        String trip = plan(MINE, RETURN, DELIVER);
        for (String escalated : List.of(
                trip.replace("b1", "b2"),
                plan(MINE, RETURN, DELIVER, RETURN),
                trip.replace("\"count\":3", "\"count\":3,\"extra\":true"),
                trip.replace("mine_iron", "/give @s diamond"),
                trip.replace("pointed", "20 36 42"),
                trip.replace("3", "4"),
                trip.replace("deliver", "confirm"),
                plan(MINE, DELIVER, RETURN),
                plan(MINE, RETURN))) {
            assertThrows(IllegalArgumentException.class,
                    () -> actions.addAll(codec.decode(escalated, ALLOWED, input(TRIP)).get(SCOUT)), escalated);
        }
        assertThrows(IllegalArgumentException.class,
                () -> actions.addAll(codec.decode(trip, ALLOWED, input("Don't " + TRIP)).get(SCOUT)));
        assertEquals(0, actions.size());
    }

    @Test void languageFixturesAuthorizeTheRequestedActionOnly() throws Exception {
        try (var stream = getClass().getResourceAsStream("/fixtures/intents.json")) {
            assertNotNull(stream);
            var rows = com.google.gson.JsonParser.parseString(
                    new String(stream.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)).getAsJsonArray();
            for (var row : rows) {
                var fields = row.getAsJsonArray();
                String body = fields.get(0).getAsString();
                var expected = new Step(fields.get(1).getAsString(), fields.get(2).getAsString(), fields.get(3).getAsInt());
                var request = input(body);
                assertEquals(Map.of(SCOUT, List.of(expected)), codec.decode(
                        plan(step(expected.action(), expected.target(), expected.count())), ALLOWED, request), body);
                assertEquals(expected.target().equals("pointed") ? expected : null, request.pointed("b1").orElse(null));
                for (String other : List.of(MINE, RETURN, DELIVER, step("stop", "self", 0),
                        step("follow", "owner", 0), step("explain", "self", 0))) {
                    if (!other.equals(step(expected.action(), expected.target(), expected.count())))
                        assertThrows(IllegalArgumentException.class, () -> codec.decode(plan(other), ALLOWED, request), body);
                }
            }
        }
    }

    @Test void holdsAreStandaloneButMovementCanEndAPlan() {
        for (String hold : List.of("stop", "wait")) {
            String order = hold.equals("wait") ? "wait here" : "stop";
            assertEquals(new Step(hold, "self", 0), input(order).local("b1").orElseThrow());
            var composite = input("come back and " + order);
            assertTrue(composite.requiresClarification(), order);
            assertTrue(composite.local("b1").isEmpty());
            assertThrows(IllegalArgumentException.class, () ->
                    codec.decode(plan(RETURN, step(hold, "self", 0)), ALLOWED, composite));
        }
        for (String movement : List.of("follow", "retreat")) {
            String order = movement.equals("follow") ? "follow me" : "retreat";
            assertEquals(List.of(new Step("return_to_owner", "owner", 0), new Step(movement, "owner", 0)),
                    codec.decode(plan(RETURN, step(movement, "owner", 0)), ALLOWED,
                            input("come back and " + order)).get(SCOUT));
        }
    }

    @Test void preserveOrderAndQuantitiesInPublishedTrips() {
        var mine = new Step("mine_iron", "pointed", 3);
        var comeBack = new Step("return_to_owner", "owner", 0);
        var deliver = new Step("deliver", "owner", 0);
        for (String text : List.of(TRIP, TRIP.replace("this iron vein", "the iron vein I'm pointing at"))) {
            var request = input(text);
            assertEquals(mine, request.pointed("b1").orElseThrow());
            var plans = codec.decode(plan(MINE, RETURN, DELIVER), ALLOWED, request);
            assertEquals(Map.of(SCOUT, List.of(mine, comeBack, deliver)), plans);
            assertThrows(UnsupportedOperationException.class, () -> plans.get(SCOUT).clear());
            assertThrows(UnsupportedOperationException.class, plans::clear);
        }
        assertEquals(List.of(mine, comeBack), codec.decode(plan(MINE, RETURN), ALLOWED,
                input("Mine three blocks from this iron vein, then come back to me.")).get(SCOUT));
    }

    @Test void rejectMalformedDocumentsIncludingDuplicateOrCoercedMembers() {
        String follow = step("follow", "owner", 0);
        String json = plan(follow);
        var request = input("Follow me.");
        assertThrows(IllegalArgumentException.class, () -> codec.decode(null, ALLOWED, request));
        assertEquals(List.of(new Step("follow", "owner", 0)), codec.decode(
                plan("{\"count\":0, \"target\":\"owner\", \"action\":\"follow\"}"), ALLOWED, request).get(SCOUT));
        for (String bad : List.of("", " ", "null", "[]", "{}", "{\"plans\":{}}", plan(), "/* */" + json,
                json.substring(0, json.length() - 1), json + json, json.replace('"', '\''),
                json.replace("\"plans\"", "\"plans\":{},\"plans\""),
                json.replace("\"action\"", "\"action\":\"stop\",\"action\""),
                json.replace("\"count\"", "\"count\":1,\"count\""),
                json.replace("\"target\"", "\"target\":\"self\",\"target\""),
                json.replace("\"plans\"", "\"command\":\"/op\", \"plans\""),
                json.replace("\"b1\"", "\"command\":[], \"b1\""),
                json.replace(",\"count\":0", ""), json.replace("\"owner\"", "null"),
                json.replace("\"follow\"", "false"), json.replace("0", "1"),
                json.replace("0", "0.0"), json.replace("0", "0e2"), json.replace("0", "\"0\""),
                json.replace("0", "-0"), json.replace("0", "true"), plan("[]"), plan("null"))) {
            assertThrows(IllegalArgumentException.class, () -> codec.decode(bad, ALLOWED, request), bad);
        }
    }

    @Test void rejectIdenticalPlansUnderDuplicateRoleKeys() {
        String follow = step("follow", "owner", 0);
        var request = input("Follow me.");
        for (String key : List.of("b1", "b\\u0031")) {
            String single = "{\"plans\":{\"%s\":[%s]}}".formatted(key, follow);
            assertEquals(List.of(new Step("follow", "owner", 0)), codec.decode(single, ALLOWED, request).get(SCOUT));
            String duplicate = "{\"plans\":{\"b1\":[%s],\"%s\":[%s]}}".formatted(follow, key, follow);
            assertThrows(IllegalArgumentException.class, () -> codec.decode(duplicate, ALLOWED, request));
        }
    }

    @Test void keepAssignmentsBoundToTheOriginalNamedRecipients() {
        var nova = new BotId(UUID.randomUUID());
        var both = Map.of("b1", SCOUT, "b2", nova);
        String mine = step("mine_iron", "pointed", 1);
        String follow = step("follow", "owner", 0);
        String reply = "{\"plans\":{\"b2\":[" + follow + "],\"b1\":[" + mine + "]}}";
        for (String alias : List.of("MineBot", "小矿工", "Nova-2", "b2", "Noah", "Ifrit", "Sooner", "Molly",
                "Frost", "Milo", "诺瓦", "Mina", "Nova2", "MB-Smith")) {
            String body = alias + ", mine the iron block I'm pointing at. Nova, follow me.";
            var request = IntentInput.from(new Envelope(alias + ",Nova", body), SNAPSHOT);
            assertEquals(body, request.message());
            assertEquals("b1, mine the iron block I'm pointing at. b2, follow me.", request.modelMessage());
            assertEquals(Map.of("b1", alias, "b2", "Nova"), request.roles());
            assertThrows(UnsupportedOperationException.class, request.roles()::clear);
            assertEquals(new Step("mine_iron", "pointed", 1), request.pointed("b1").orElseThrow());
            assertTrue(request.pointed("b2").isEmpty());
            assertEquals(Map.of(SCOUT, List.of(new Step("mine_iron", "pointed", 1)),
                    nova, List.of(new Step("follow", "owner", 0))), codec.decode(reply, both, request));
            for (String invalid : List.of(reply.replace("b1", "b3"), reply.replace("b2", "b1"),
                    reply.replace(follow, mine), reply.replace(mine, follow), plan(mine)))
                assertThrows(IllegalArgumentException.class, () -> codec.decode(invalid, both, request));
            assertThrows(IllegalArgumentException.class, () -> codec.decode(reply, ALLOWED, request));
            assertThrows(IllegalArgumentException.class, () -> codec.decode(reply, Map.of("b1", nova, "b2", nova), request));
        }
        var dedup = IntentInput.from(new Envelope("Nova,ＮＯＶＡ,小明", "小明, follow me. Nova, stop now."), SNAPSHOT);
        assertEquals("b2, follow me. b1, stop now.", dedup.modelMessage());
        assertEquals(List.of("Nova", "小明"), List.copyOf(dedup.roles().values()));
        for (String invalid : List.of("Scout, mine the iron block I'm pointing at. Nova, follow me.",
                "Nova, follow me. Nova, mine the iron block I'm pointing at.",
                "MineBot, mine the iron block I'm pointing at. Nova, don't follow me.",
                "Mine the iron block I'm pointing at. Nova, follow me.")) {
            var request = IntentInput.from(new Envelope("MineBot,Nova", invalid), SNAPSHOT);
            assertThrows(IllegalArgumentException.class, () -> codec.decode(reply, both, request));
            assertTrue(request.pointed("b1").isEmpty());
        }
    }

    @Test void ambiguousOrUnsupportedInstructionsCanOnlyClarify() {
        String clarify = step("clarify", "self", 0);
        for (String text : List.of(
                "Don't mine yet", "Don't stop", "Stop after mining", "Do not follow me.", "Don’t mine 3 iron ore.",
                "Mine three blocks from this iron vein if it is safe.", "If you can, mine three iron ore blocks.",
                "Unless I stop you, follow me.", "Mine three iron ore blocks?","I wouldn't mine three iron ore blocks.",
                "Please don't give me the drops.", "Stop following me.", "Give her the drops.", "Give it to me.",
                "Mine that.", "I have three torches. Mine iron.", "Mine iron at 3 4 5.", "Mine iron in 3 minutes.",
                "Mine three diamonds.", "Mine three or five iron ore blocks.", "Mine nine blocks from this iron vein.",
                "Build a six-block bridge.", "Build a three-block bridge and confirm.", "Bridge three blocks if ready.",
                "Mine three iron ore blocks, then bridge three blocks.", "Mine three blocks, then follow me.",
                "Stop then mine three iron ore blocks.", "Follow me and then give me the drops.", "Resume work.",
                "Join.", "Leave.", "Rename Scout.", "Confirm.", "Skin reset.")) {
            var request = input(text);
            assertEquals(List.of(new Step("clarify", "self", 0)), codec.decode(plan(clarify), ALLOWED, request).get(SCOUT));
            assertTrue(request.pointed("b1").isEmpty(), text);
            for (String other : List.of(MINE, RETURN, DELIVER, step("bridge_preview", "pointed", 3),
                    step("follow", "owner", 0), step("stop", "self", 0), step("wait", "self", 0))) {
                assertThrows(IllegalArgumentException.class, () -> codec.decode(plan(other), ALLOWED, request), text);
            }
        }
    }

    @Test void bindNumeralsAndWordsToTheIndividualSkillLimit() {
        var numbers = List.of("one", "two", "three", "four", "five", "six", "seven", "eight");
        for (int i = 1; i <= 8; ++i) {
            for (String number : List.of(numbers.get(i - 1), Integer.toString(i))) {
                var mine = input("Mine " + number + " blocks from this iron vein.");
                var bridge = input("Build a " + number + "-block bridge.");
                var mining = step("mine_iron", "pointed", i);
                var preview = step("bridge_preview", "pointed", i);
                assertEquals(i, codec.decode(plan(mining), ALLOWED, mine).get(SCOUT).getFirst().count());
                if (i <= 5)
                    assertEquals(i, codec.decode(plan(preview), ALLOWED, bridge).get(SCOUT).getFirst().count());
                else assertThrows(IllegalArgumentException.class, () -> codec.decode(plan(preview), ALLOWED, bridge));
                assertThrows(IllegalArgumentException.class, () -> codec.decode(plan(preview), ALLOWED, mine));
            }
        }
    }

    @Test void neverMultiplySharedQuantitiesOrAcceptOnlyPartOfAnAssignment() {
        var both = Map.of("b1", SCOUT, "b2", new BotId(UUID.randomUUID()));
        String twice = "{\"plans\":{\"b1\":[%s],\"b2\":[%s]}}";
        var shared = IntentInput.from(new Envelope("A,B", "Mine three blocks from this iron vein."), SNAPSHOT);
        assertTrue(shared.requiresClarification());
        assertThrows(IllegalArgumentException.class, () -> codec.decode(twice.formatted(MINE, MINE), both, shared));
        var invalid = IntentInput.from(new Envelope("A,B", "B, follow me. A, give it to me."), SNAPSHOT);
        assertTrue(invalid.requiresClarification());
        var follow = step("follow", "owner", 0);
        assertThrows(IllegalArgumentException.class,
                () -> codec.decode(twice.formatted(step("clarify", "self", 0), follow), both, invalid));
        var everyone = IntentInput.from(new Envelope("A,B", "Please follow me."), SNAPSHOT);
        assertFalse(everyone.requiresClarification());
        assertEquals(2, codec.decode(twice.formatted(follow, follow), both, everyone).size());
        var named = IntentInput.from(new Envelope("A,B", "B, Follow me.   A, Mine 3 blocks of iron ore!"), SNAPSHOT);
        assertEquals("b2, Follow me.   b1, Mine 3 blocks of iron ore!", named.modelMessage());
        assertEquals(2, codec.decode(twice.formatted(MINE, follow), both, named).size());
    }

    @Test void ambiguousAliasesCannotTurnQualifiersIntoImmediateOrders() {
        assertQualifierNeedsClarification(List.of("Tomorrow", "Otherwise", "Perhaps", "Don't", "DON’T", "No",
                "Not", "Never", "If", "Unless", "Avoid", "Wait", "Stop", "Later", "Soon", "MONDAY", "Tonight",
                "Someday", "Next-week", "Afterwards", "Whenever", "Once", "Provided", "Assuming", "Only-if",
                "Possibly", "Probably", "Hopefully", "Might", "Maybe!", "Ｔｏｍｏｒｒｏｗ", "4pm", "19:30"));
    }

    @Test void recurringTimesCannotGrantImmediateOrders() {
        assertQualifierNeedsClarification(List.of("Mondays", "Tuesdays", "Wednesdays", "Thursdays", "Fridays",
                "Saturdays", "Sundays", "Weekends", "Weekdays", "Mornings", "Afternoons", "Evenings", "Nights",
                "Hourly", "Daily", "Weekly", "Monthly", "Yearly", "Nightly", "Fortnightly", "Quarterly",
                "Annually", "Biweekly", "Twice", "Often", "Sometimes", "Frequently", "Regularly", "EveryHour",
                "Seasonally", "Winters", "Spring", "Every-summer", "Autumn", "NextFall"));
    }

    @Test void dateAndTimePrefixesCannotGrantImmediateOrders() {
        assertQualifierNeedsClarification(List.of("2027-03-27", "12/25", "Monday", "Fri", "September", "Jan2",
                "3rd", "June-15th", "11:30pm", "5am", "18:15:30", "8p.m.", "10min", "Noon", "Midnight",
                "Sunset", "Daybreak", "Nightfall", "Eventually", "Subsequently", "Later-on"));
    }

    private void assertQualifierNeedsClarification(List<String> names) {
        var both = Map.of("b1", new BotId(UUID.randomUUID()), "b2", SCOUT);
        String reply = "{\"plans\":{\"b1\":[%s],\"b2\":[%s]}}".formatted(step("follow", "owner", 0), MINE);
        for (String name : names) {
            String body = name + ", mine three iron ore blocks.";
            var request = IntentInput.from(new Envelope(name, body), SNAPSHOT);
            assertTrue(request.requiresClarification(), name);
            assertTrue(request.pointed("b1").isEmpty());
            assertThrows(IllegalArgumentException.class, () -> codec.decode(plan(MINE), ALLOWED, request));
            var duo = IntentInput.from(new Envelope("Nova," + name, "Nova, follow me. " + body), SNAPSHOT);
            assertTrue(duo.requiresClarification(), name);
            assertTrue(duo.pointed("b2").isEmpty());
            assertThrows(IllegalArgumentException.class, () -> codec.decode(reply, both, duo));
            var unqualified = IntentInput.from(new Envelope(name, "Mine three iron ore blocks."), SNAPSHOT);
            assertEquals(3, codec.decode(plan(MINE), ALLOWED, unqualified).get(SCOUT).getFirst().count());
        }
    }
}
