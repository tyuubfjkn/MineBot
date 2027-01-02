package dev.minebot;

import carpet.patches.EntityPlayerMPFake;
import carpet.patches.FakeClientConnection;
import com.mojang.authlib.GameProfile;
import dev.minebot.OverheadTest.Viewer;
import dev.minebot.bot.BotId;
import dev.minebot.bot.SessionManager;
import dev.minebot.task.Step;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.game.ServerboundPlayerLoadedPacket;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;

public final class ThornsTest {
    private static final BotId ID = new BotId(UUID.fromString("00000000-0000-4000-8000-0000000007a7"));

    @GameTest(environment = "minebot-gametest:thorns", maxTicks = 400)
    public void protectOnlyHumansFromBoundBody(GameTestHelper test) throws ReflectiveOperationException {
        var server = test.getLevel().getServer();
        server.setUsesAuthentication(true);
        server.setUsingWhitelist(true);
        server.setEnforceWhitelist(true);
        for (int x = 1; x <= 3; x++)
            for (int z = 1; z <= 3; z++) test.setBlock(x, 0, z, Blocks.STONE);
        var camp = test.absolutePos(new BlockPos(2, 1, 2));
        var owner = new Viewer(test, camp.west(), "Captain");
        var visitor = new Viewer(test, camp.east(), "Visitor").player;
        var profile = new GameProfile(UUID.fromString("00000000-0000-8000-8000-0000000007a8"), "MB-Neutral");
        var neutral = EntityPlayerMPFake.respawnFake(server, test.getLevel(), profile, ClientInformation.createDefault());
        new SessionFixture(test, neutral);
        neutral.snapTo(Vec3.atBottomCenterOf(camp.north()), 0, 0);
        server.getPlayerList().placeNewPlayer(new FakeClientConnection(PacketFlow.SERVERBOUND), neutral,
                CommonListenerCookie.createInitial(profile, false));
        neutral.setGameMode(GameType.SURVIVAL);
        neutral.connection.handleAcceptPlayerLoad(new ServerboundPlayerLoadedPacket());
        var world = server.getWorldPath(LevelResource.ROOT);
        var ownerId = owner.player.getUUID();
        var loaded = CompletableFuture.supplyAsync(() -> {
            try {
                var config = Files.writeString(world.resolve("thorns-test.json"), """
                        {"bots":[{"world":"%s","id":"%s","owner":"%s",
                         "body":"00000000-0000-8000-8000-0000000007a7","name":"MB-Thorns",
                         "camp":{"dimension":"minecraft:overworld","x":%d,"y":%d,"z":%d}}]}
                        """.formatted(world.toAbsolutePath().normalize().getFileName(), ID.value(),
                                ownerId, camp.getX(), camp.getY(), camp.getZ()));
                return SessionFixture.prepareSession(config, world);
            } catch (IOException ex) {
                throw new AssertionError(ex);
            }
        });
        owner.fixture.whenActive(test, loaded, manager -> {
            owner.fixture.joinActive(ID);
            test.startSequence().thenWaitUntil(() -> test.assertTrue(manager.body(ID).isPresent(), "Joining"))
                    .thenExecuteAfter(6, () -> exercise(test, manager, owner, visitor, neutral));
        });
    }

    private static boolean reflected(GameTestHelper test, ServerPlayer attacker, ServerPlayer wearer) {
        GameTestApi.resetDamageTimers(attacker);
        GameTestApi.resetDamageTimers(wearer);
        var chest = new ItemStack(Items.IRON_CHESTPLATE);
        // Test only. 7 * 15% guarantees the post-attack effect, including two extra durability loss.
        chest.enchant(wearer.registryAccess().lookupOrThrow(Registries.ENCHANTMENT)
                .getOrThrow(Enchantments.THORNS), 7);
        wearer.setItemSlot(EquipmentSlot.CHEST, chest);
        float before = wearer.getHealth(), attackingHealth = attacker.getHealth();
        attacker.attack(wearer);
        test.assertTrue(wearer.getHealth() < before, "Incoming attack was cancelled");
        test.assertTrue(wearer.getItemBySlot(EquipmentSlot.CHEST) == chest && chest.getDamageValue() >= 3,
                "No Thorns wear on " + wearer.getScoreboardName() + ": " + chest.getDamageValue());
        return attacker.getHealth() < attackingHealth;
    }

    private static boolean hurt(GameTestHelper test, ServerPlayer victim, DamageSource source) {
        GameTestApi.resetDamageTimers(victim);
        float hp = victim.getHealth();
        boolean applied = victim.hurtServer(victim.level(), source, 2);
        test.assertTrue(applied == (victim.getHealth() < hp), "Unexpected damage result");
        return applied;
    }

    private static void exercise(GameTestHelper test, SessionManager manager, Viewer owner,
                                 ServerPlayer visitor, ServerPlayer neutral) {
        var bot = manager.body(ID).orElseThrow();
        var slot = manager.task(ID).orElseThrow();
        var players = test.getLevel().getServer().getPlayerList();
        for (var player : List.of(owner.player, visitor, neutral, bot)) {
            test.assertTrue(player.gameMode() == GameType.SURVIVAL && !players.isOp(player.nameAndId()),
                    "Expected ordinary survival players");
            test.assertTrue(player.canHarmPlayer(bot) && bot.canHarmPlayer(player), "PvP disabled");
        }
        var thorns = bot.damageSources().thorns(bot);
        test.assertTrue(thorns.getEntity() == bot && thorns.getDirectEntity() == bot, "Unexpected attribution");
        var failures = new ArrayList<String>();
        if (hurt(test, owner.player, thorns)) failures.add("idle body hurt owner");
        var ticket = slot.begin(UUID.randomUUID());
        test.assertTrue(slot.accept(ticket, List.of(new Step("mine_iron", "pointed", 1))), "Mining not active");
        owner.literals.clear();
        if (reflected(test, visitor, bot)) failures.add("equipped body reflected damage to visitor");
        test.assertTrue(!slot.isCurrent(ticket) && slot.plan().isEmpty(), "Injury did not interrupt work");
        if (owner.literals.size() != 1 || !owner.literals.getFirst().contains("HP 19.8/20")
                || !owner.literals.getFirst().contains("stopped"))
            failures.add("expected one body injury warning " + owner.literals);
        manager.stop(owner.player.getUUID(), ID);
        var stopped = slot.outcome();
        if (hurt(test, visitor, thorns)) failures.add("stopped body hurt visitor");
        if (hurt(test, owner.player, bot.damageSources().playerAttack(bot))) failures.add("direct body attack");
        test.assertTrue(slot.held() && slot.outcome().equals(stopped), "Stop lost");

        test.assertTrue(reflected(test, owner.player, visitor), "Ordinary Thorns stopped working");
        owner.literals.clear();
        test.assertTrue(hurt(test, visitor, neutral.damageSources().thorns(neutral)), "Unbound fake blocked");
        test.assertTrue(hurt(test, neutral, thorns), "Fake victim protected");
        var detached = EntityPlayerMPFake.respawnFake(test.getLevel().getServer(), test.getLevel(),
                bot.getGameProfile(), ClientInformation.createDefault());
        test.assertTrue(hurt(test, visitor, bot.damageSources().thorns(detached)), "Matched a stale body by UUID");
        manager.onDamage(detached);
        if (!owner.literals.isEmpty() || manager.watch().capture(owner.player, ID).bodyHits() != 1)
            failures.add("unrelated fake or visitor attributed to managed body " + owner.literals);
        var mob = test.spawnWithNoFreeWill(GameTestApi.cow(), 2, 1, 3);
        float hp = mob.getHealth();
        mob.hurtServer(bot.level(), thorns, 2);
        test.assertTrue(mob.getHealth() < hp, "Mob victim protected");
        mob.discard();
        test.assertTrue(failures.isEmpty(), "Damage regressions " + failures);
        frostWalker(test, manager, bot, visitor, neutral);
        test.succeed();
    }

    private static void frostWalker(GameTestHelper test, SessionManager manager, ServerPlayer bot,
                                    ServerPlayer visitor, ServerPlayer neutral) {
        var level = bot.level();
        var water = bot.blockPosition().south().below();
        test.assertFalse(manager.workZone().permits(ID, water), "Water must be outside the work zone");
        for (var player : List.of(visitor, neutral, bot)) {
            level.setBlockAndUpdate(water, Blocks.WATER.defaultBlockState());
            var boots = new ItemStack(Items.IRON_BOOTS);
            boots.enchant(player.registryAccess().lookupOrThrow(Registries.ENCHANTMENT)
                    .getOrThrow(Enchantments.FROST_WALKER), 2);
            player.setItemSlot(EquipmentSlot.FEET, boots);
            player.setOnGround(true);
            test.assertTrue(level.getBlockState(player.blockPosition().below()).is(Blocks.STONE),
                    "Frost Walker needs a dry bank");
            EnchantmentHelper.runLocationChangedEffects(level, player);
            test.assertTrue(level.getBlockState(water).is(player == bot ? Blocks.WATER : Blocks.FROSTED_ICE),
                    "Unexpected Frost Walker write for " + player.getScoreboardName());
            test.assertTrue(player.getItemBySlot(EquipmentSlot.FEET) == boots
                    && !hurt(test, player, player.damageSources().hotFloor()), "Lost heat immunity or equipment");
        }
    }
}
