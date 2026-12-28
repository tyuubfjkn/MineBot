package dev.minebot.model;

import dev.minebot.task.Step;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Set;
import static org.junit.jupiter.api.Assertions.*;

class AgentDecisionTest {
    private final PlanCodec codec = new PlanCodec();
    private final Set<String> actors = Set.of("b1", "b2");
    private static final String MINE = """
            {"action":"mine_iron","target":"ore_A","count":3}""";
    private static final String FOLLOW = """
            {"action":"follow","target":"owner","count":0}""";
    private static final String PLAN = """
            {"decision":"plan","plans":{"b1":[%s,%s],"b2":[%s]},"total":3}"""
            .formatted(MINE, FOLLOW, FOLLOW);

    @Test void typedDecisionsBindRolesAndAllowAnUnscriptedShortPlan() {
        for (var kind : List.of("reply", "ask", "continue", "finish")) {
            String text = "{\"decision\":\"" + kind + "\",\"message\":\"先等等。\"}";
            var decision = codec.decision(text, actors);
            assertEquals(kind, decision.kind().name().toLowerCase(java.util.Locale.ROOT));
            assertEquals("先等等。", decision.message());
            assertTrue(decision.plans().isEmpty());
        }
        var planned = codec.decision(PLAN, actors);
        assertEquals(3, planned.total());
        assertEquals(List.of(new Step("mine_iron", "ore_A", 3), new Step("follow", "owner", 0)),
                planned.plans().get("b1"));
        assertThrows(UnsupportedOperationException.class, () -> planned.plans().clear());
        assertThrows(UnsupportedOperationException.class, () -> planned.plans().get("b1").clear());
    }

    @Test void sharedPlanIncludesEveryRoleUnlessExplicitlyOverridden() {
        var team = java.util.stream.IntStream.rangeClosed(1, 255).mapToObj(i -> "b" + i)
                .collect(java.util.stream.Collectors.toSet());
        var plan = codec.decision(PLAN.replace("\"b2\"", "\"all\""), team);
        assertEquals(255, plan.plans().size());
        assertEquals("follow", plan.plans().get("b255").getFirst().action());
        assertEquals("mine_iron", plan.plans().get("b1").getFirst().action());
    }

    @Test void malformedAndUntrustedOutputNeverBecomesAnOrder() {
        for (String bad : List.of("", "null", "{}", PLAN + PLAN, PLAN.replace("plan\"", "reply\""),
                PLAN.replace("b1", "b3"), PLAN.replace("b1", "b\\u0032"), PLAN.replace("b2", "owner"),
                PLAN.replace("ore_A", "pointed"), PLAN.replace("ore_A", "ore_B"),
                PLAN.replace("mine_iron", "attack"), PLAN.replace("mine_iron", "/op @s"),
                PLAN.replace("mine_iron", "bridge"), PLAN.replace("follow", "confirm"),
                PLAN.replace("follow", "execute"), PLAN.replace("owner", "b2"),
                PLAN.replace("3", "3.0"), PLAN.replace("3", "\"3\""), PLAN.replace("0", "-0"),
                PLAN.replace("3", "9"), PLAN.replace("total\":3", "total\":3,\"total\":1"),
                PLAN.replace("decision\"", "decision\":\"ask\",\"decision\""),
                PLAN.replace("target\"", "target\":\"owner\",\"target\""),
                PLAN.replace(MINE, MINE + "," + MINE + "," + MINE), PLAN.replace(FOLLOW, FOLLOW + "," + MINE),
                PLAN.replace("plans\"", "command\":\"/give @s diamond\",\"plans\""),
                "{\"decision\":\"continue\",\"extra\":1}", "{\"decision\":\"reply\"}",
                "{\"decision\":\"ask\",\"message\":\"  \"}", "{\"decision\":\"reply\",\"message\":\"\\ud800\"}",
                "{\"decision\":\"reply\",\"message\":\"bad\\n/give\"}", PLAN + " ".repeat(65536))) {
            assertThrows(IllegalArgumentException.class, () -> codec.decision(bad, actors), bad);
        }
    }
}
