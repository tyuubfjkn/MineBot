# MineBot 0.4.0 Survival Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Keep live companions with their owner across death, revive dead companions, and present dependable names, messages and grouped commands.

**Architecture:** Preserve the world-owned player body and stable binding. Use the existing server-thread ticket guard for permissions and cancellation, the save receipts for death, and one canonical parsed Order for both grammars. Keep version-specific adapters under src/targets.

**Tech Stack:** Fabric, Carpet, Java 25 (21 for 1.21.11 runtime), Gradle wrapper, JUnit, Fabric GameTest and disposable client probes.

**Spec:** [Approved design](../specs/2027-01-01-minebot-survival-design.md). Read the relevant numbered sections with each task.

## Global Constraints

- Direct MainBranch. Never access running servers, user worlds, real credentials or paid models. Use only new loopback fixtures, simulated identities and local model doubles. No client installation until acceptance.
- Test 26.4 first, then 26.4.1, 26.3, 26.2, 26.1.2, 1.21.11. Keep both old saves and UUIDs. No spectator control, staff impersonation, inventory grants or implicit construction permission.
- Commands and in-game copy in English. Preserve legacy aliases without sending an unintended model request. Keep bounded main-thread work and existing mod dependencies.
- Paths below are relative to src/main/java/dev/minebot (M), src/test/java/dev/minebot (T), src/gametest/java/dev/minebot (G), src/clienttest/java/dev/minebot/preview (P) and src/targets (V). New focused production helpers and matching tests belong to their owning package.
- For every task run the test first and record its failure. On a warmed cache use JDK 25, GRADLE_USER_HOME set to project .gradle-local, `.\gradlew.bat --offline --max-workers=4 --console=plain :test clientProbeJar runGameTest`. Focus with `:test --tests '*ClassName*'` for pure tests. Run full coverage after integration. Commit only task paths.

## Review Focus

- Death, replacement and stale disconnect can happen in adjacent ticks. Only a verified same-connection replacement can resume control.
- Multiple bots may race one anchor charge or landing cell. Each charge and physical space has one claimant.
- A delayed model answer, supply pause or damage interrupt cannot restart cancelled work.
- An operation word may also be a registered name. Preserve text whitespace, free paths and single-use local authorization.
- The scoreboard team and a failed alias save must never leak or redirect another player's name.

---

### Task 1: Retain a living companion through owner death

**Files:** M/MineBot.java, M/LocalSessions.java, M/bot/SessionManager.java, M/bot/LocalModel.java, M/command/CommandAccess.java, M/task/TaskSlot.java, T/LocalSessionsTest.java, T/bot/LocalModelTest.java, G/DeliveryTest.java, P/PreviewProbe.java. Spec §2 and §6.

**Interfaces:** Consume server death/disconnect and AFTER_RESPAWN. Produce SessionManager.onOwnerRespawn(ServerPlayer previous, ServerPlayer current) and separate retained-body validity from permission to execute.

- [ ] Change the integrated probe to require `b == originalBody`, original connection, 15 health, 14 food and 7 diamonds, then active follow after replacing owner without another join or follow. Test death and stale connection denial, late replies, no work lease, preserved stop/wait, and hardcore spectator dismissal.
- [ ] Run local model/session tests and the death probe against the old behavior to expose the cleanup error.
- [ ] Capture standalone follow intent before cancellation. Keep healthy online bodies alive during the death screen. Cancel pending actions, drop credits, authorizations and old replies. Pause this local model's access while retaining remaining budget only for this connection. Revoke fully on real disconnect, authority loss, world close or LAN publication. Preserve real deaths and pending receipts.
- [ ] Verify identity, world server, connection, current player list, liveness, permission and quotas when rebinding. Restore only explicit continuous follow via Runner, including deferred safe retry. Reject stale callbacks and non-owners. Test first join diagnostics for absent safe ground, identity and unreadable data without another registration.
- [ ] Run the full project checks and commit with `git commit -m "Keep living companions across verified owner respawns" -- <owned paths>`.

### Task 2: Pet-style following

**Files:** M/nav/FollowTask.java, M/world/WorldWatch.java, M/task/Runner.java, M/world/ActionGuard.java, G/FollowTest.java, G/nav/TimedFollow.java, P/PreviewProbe.java. Spec §2.

**Interfaces:** FollowTask.tick(Ticket, ServerPlayer, boolean) distinguishes standalone follow from retreat, return and walkTo. Keep the existing Outcome and fixed-path contracts.

- [ ] Add near/far tests with squared distances 11.9² and 144 both during ordinary following and after player respawn. Cover competing bots, lava, riders, initially occupied or unloaded ground, interrupted movement, cross-dimension and explicit wait/stop.
- [ ] Run runGameTest. Confirm walking alone misses instant safe return.
- [ ] For continuous follow only, walk below 12 blocks. At or above 12 attempt bounded same-dimension placement near the current owner. Check loaded terrain, standability, border, hazards, collision, reservations, current ticket and ownership again just before moving. Release movement and reset path, velocity and fall. Never force chunks. Report obstruction once and retry when conditions change.
- [ ] Retain the existing walking-only navigation coverage. Run the full checks and commit with `git commit -m "Safely catch up during continuous companion follow" -- <owned paths>`.

### Task 3: Automatic revival and verified payment

**Files:** M/bot/{RespawnCoordinator,SessionManager,BodySave,SurvivalRestore}.java, M/carpet/CarpetBody.java, T/bot/{RespawnCoordinatorTest,BodySaveTest}.java, G/RestoreTest.java, P/{AnchorProbe,HardcoreProbe,PreviewProbe}.java. Spec §3.

**Interfaces:** Respect the existing Death nonce and keep-inventory snapshot. RespawnCoordinator.tick() owns per-owner FIFO admissions. Keep restore.died() bodies unavailable until the new verified body is ready.

- [ ] Test first claimant retry before a second bot, real owner death in both orders with a companion, owner respawn, stop vs leave, freeze, restart, paid receipt failure, depleted anchor, destroyed bed, blocked bed and hardcore. Require one body, at most one charge per successful claim, and no duplicated inventory or XP.
- [ ] Run RespawnCoordinatorTest and the relevant game and anchor probes to expose bypass and waiting delays.
- [ ] Respect first pending automatic claim before backoff. Retry the first safe loaded tick, wake upon owner return or terrain readiness, bound waits and give distinct reasons after 1 second. Recheck latest valid owner spawn, vanilla fallback and dimension. Delay success until save confirmation. Preserve locks on ambiguous recovery. Persist ordering compatibly. Handle simultaneous death before either player replacement is considered ready.
- [ ] Instrument at least 20 loaded respawns per target, with 95% within 1 second, record actual max, separate queue time from batched load, no artificial timer. Run checks and commit with `git commit -m "Recover companion deaths promptly without replaying saves or anchor charges" -- <owned paths>`.

### Task 4: Damage identity and safety messages

**Files:** M/world/{ActionGuard,LocalSafety,WorldWatch}.java, M/bot/SessionManager.java, G/PlayerProtectionTest.java, G/FollowTest.java and T/world/ damage tests. Spec §1.

**Interfaces:** SessionManager.onDamage(ServerPlayer) and ActionGuard.damage(BotId, ServerPlayer) feed local risk checks. Resolve an exact managed body by identity.

- [ ] Exercise 5 ordinary owner hits with 1 and 3 companions and assert 0 ordinary warnings. Test bystander and unrelated fake silence, per-companion name and remaining health, low health, death, repeated hits, preserved follow and safe interruption of work.
- [ ] Run protection GameTests to expose the old broadcast.
- [ ] Separate ordinary hits from concrete imminent danger. Coalesce by damaged companion and reason for 60 ticks, with immediate escalation. Keep actual hazard checks independent, alert affected visible players at 8 blocks, exclude 8.01 and occluded players. Do not suppress the private stop receipt. Prevent duplicate team warnings.
- [ ] Run full checks and commit with `git commit -m "Route damage feedback to the affected companion owner" -- <owned paths>`.

### Task 5: Grouped commands

**Files:** M/command/{Order,MineBotCommand,AiCommand,LocalOrder}.java, M/client/MineBotScreen.java, M/LocalSessions.java, affected in-game usage strings, T/command/{OrderTest,LocalOrderTest,EnvelopeTest}.java, P/CommandProbe.java. Spec §4.

**Interfaces:** Order.parse(String) returns the existing leaf operation. MineBotCommand routes the original single-use local raw input exactly once before parsing. Reuse the existing execution and permission gates.

- [ ] Assert `Order.parse("command follow stop").selector().equals("stop")`, exact preserved talk body, valid/invalid group pairs, restricted help and completions, old forms, invalid credentials and free-model boundary. Check permission-filtered first-level suggestions in CommandProbe.
- [ ] Run OrderTest and confirm missing grammar.
- [ ] Expose talk, command, bot, config, admin and help. Classify all 22 operations exactly as §4. Keep /minebot stop all, Esc and hidden flat aliases with a once-only success migration hint. No /ai to paid talk. Preserve limits 0–255 and target handling. Use grouped examples throughout current UI and errors.
- [ ] Verify grouped and flat inputs execute once with the same permissions and that free commands make zero model calls. Run full checks and commit with `git commit -m "Group MineBot commands and preserve safe aliases" -- <owned paths>`.

### Task 6: A committed name across display surfaces

**Files:** M/bot/{ProfileStore,BotRegistry,SessionManager}.java, M/carpet/CarpetBody.java, M/command/AiCommand.java, M/display/OverheadStatus.java, M/mixin and matching mixin JSON, V version adapters, T/bot/ProfileStoreTest.java, G/OverheadTest.java, P/PreviewProbe.java. Spec §5.

**Interfaces:** Preserve identity and internal GameProfile, use the last committed BotRegistry.displayName on each exact managed body. Update per-viewer text, tab display and system events in place.

- [ ] Test two distinct managed names, a matching human name, durable rename, failed save, reset, tracking loss, team rules, invisibility, repeated join and death. Verify the targeted body, displayed text first line and Tab entry by UUID. Assert original identity and team unchanged.
- [ ] Run OverheadTest and preview against the existing status-only nameplate.
- [ ] Apply the alias before join, expose it on system events and Tab, suppress only the managed native tag. Keep real scoreboard rules. Use an API-specific version fallback for older clients, fail closed on conflicting team membership. Update existing viewers after durable rename. Remove all stale labels on exit.
- [ ] Run full checks and commit with `git commit -m "Display saved companion names on tracked player bodies" -- <owned paths>`.

### Task 7: Version and cross-version acceptance

**Files:** gradle.properties, P/MigrationProbe.java, README.md, CHANGELOG.md, docs/commands.md, docs/testing/singleplayer.md, docs/testing/fabric-versions.md, docs/testing/survival-0.4.md, relevant current guides. Spec §6.

**Interfaces:** Preserve isolated test-only source sets and the existing distribution checks. Use semantic version 0.4.0 with 0.3.0 rollback.

- [ ] Probe 0.3.0 upgrade with an old identity and require preserved name, inventory and binding. Confirm packaged content has no probes, secrets or fixtures. Update the version and current guides. Keep dated historical evidence intact.
- [ ] Run `.\gradlew.bat --max-workers=4 "-Ptarget=$target" build :admin:test clientProbeJar runGameTest verifyDistribution --rerun-tasks --continue` with MINEBOT_SCALE_TEST=1. Inspect fresh XML, movement and respawn receipts, hashes and per-target probe logs. Validate disposable singleplayer, LAN guest, dedicated boot/restart and version adapters. Distinguish automated observations from real two-client visual checks and paid AI.
- [ ] Document actual results and limitations, then commit with `git commit -m "Prepare MineBot 0.4.0 and record survival acceptance" -- <owned paths>`. Review the complete diff. Verify remote ancestry and push MainBranch without force. Check remote SHA.
- [ ] Verify client process, installed profile and dependency hashes. Back up the exact previous mod, swap only its JAR and compare every other mod hash. Dispose only verified owned temporary directories, keep rollback and receipts. No live server action.
