package dev.minebot;

import com.google.common.collect.ImmutableMultimap;
import com.mojang.authlib.GameProfile;
import com.mojang.authlib.SignatureState;
import com.mojang.authlib.minecraft.MinecraftProfileTexture;
import com.mojang.authlib.minecraft.MinecraftProfileTextures;
import com.mojang.authlib.properties.Property;
import com.mojang.authlib.properties.PropertyMap;
import com.mojang.authlib.services.ProfileResult;
import com.mojang.authlib.services.response.NameAndId;
import dev.minebot.OverheadTest.Viewer;
import dev.minebot.bot.BotId;
import dev.minebot.bot.SessionManager;
import dev.minebot.skin.SkinService;
import java.io.IOException;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.stream.IntStream;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket.Entry;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.PlayerModelPart;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.storage.LevelResource;

public final class AppearanceTest {
    private static final BotId ID = new BotId(UUID.fromString("00000000-0000-4000-8000-000000000820"));
    private static final UUID BODY = UUID.fromString("00000000-0000-8000-8000-000000000820");
    private static final UUID SOURCE = UUID.fromString("00000000-0000-4000-8000-000000000821");
    private static final String URL = "https://textures.minecraft.net/texture/" + "e".repeat(64);
    private static final Property SKIN = new Property("textures", Base64.getEncoder().encodeToString("""
            {"profileId":"00000000000040008000000000000821","profileName":"ExampleFox","textures":{"SKIN":{"url":"%s"}}}
            """.formatted(URL).getBytes(StandardCharsets.UTF_8)), "c2ln");

    @GameTest(environment = "minebot-gametest:appearance", maxTicks = 600)
    public void appearancePreservesBody(GameTestHelper test) throws ReflectiveOperationException {
        var server = test.getLevel().getServer();
        server.setUsesAuthentication(true);
        server.setUsingWhitelist(true);
        server.setEnforceWhitelist(true);
        var world = server.getWorldPath(LevelResource.ROOT);
        for (int x = 0; x <= 4; x++) test.setBlock(x, 0, 2, Blocks.STONE);
        var camp = test.absolutePos(new BlockPos(2, 1, 2));
        var owner = new Viewer(test, camp.west(2), "KeeperFox");
        var ownerId = owner.player.getUUID();
        var loaded = CompletableFuture.supplyAsync(() -> {
            try {
                var dir = Files.createDirectory(world.resolve("appearance"));
                Files.writeString(dir.resolve("skins.json"), """
                        {"skins":[{"name":"Frostfox","player":"ExampleFox"}]}
                        """);
                var config = Files.writeString(dir.resolve("bots.json"), """
                        {"bots":[{"world":"%s","id":"%s","owner":"%s","body":"%s","name":"MB-Fox",
                         "camp":{"dimension":"minecraft:overworld","x":%d,"y":%d,"z":%d}}]}
                        """.formatted(world.toAbsolutePath().normalize().getFileName(), ID.value(),
                                ownerId, BODY, camp.getX(), camp.getY(), camp.getZ()));
                return SessionFixture.prepareSession(config, world);
            } catch (IOException ex) {
                throw new AssertionError(ex);
            }
        });
        owner.fixture.whenReady(test, loaded, manager -> {
            stubSource(manager.skins());
            manager.join(ownerId, ID);
            test.startSequence().thenWaitUntil(() -> online(test, manager))
                    .thenExecute(() -> exercise(test, manager, owner, camp));
        });
    }

    private void exercise(GameTestHelper test, SessionManager manager, Viewer owner, BlockPos camp) {
        var original = manager.body(ID).orElseThrow();
        var ownerProfile = owner.player.getGameProfile();
        original.setHealth(7);
        original.getFoodData().setFoodLevel(9);
        var pick = new ItemStack(Items.IRON_PICKAXE);
        pick.setDamageValue(23);
        original.setItemSlot(EquipmentSlot.MAINHAND, pick);
        original.setItemSlot(EquipmentSlot.HEAD, new ItemStack(Items.IRON_HELMET));
        original.getInventory().setItem(12, new ItemStack(Items.COBBLESTONE, 17));
        var bag = inventory(original);
        var selected = manager.skins().select(ID, "Frostfox").toCompletableFuture();
        owner.fixture.await("Skin selection", selected);
        test.startSequence().thenWaitUntil(() -> test.assertTrue(selected.isDone(), "Selecting"))
                .thenExecute(() -> {
                    test.assertTrue(selected.resultNow(), "Selection rejected");
                    test.assertTrue(manager.body(ID).orElseThrow() == original, "Respawn during selection");
                    test.assertTrue(original.getGameProfile().properties().isEmpty(), "Changed live skin");
                    test.assertValueEqual(additions(owner).size(), 1, "Extra player initialization");
                    manager.leave(ownerProfile.id(), ID);
                    manager.join(ownerProfile.id(), ID);
                    test.startSequence().thenWaitUntil(() -> online(test, manager))
                            .thenExecute(() -> rejoined(test, manager, owner, camp, ownerProfile, bag));
                });
    }

    private void rejoined(GameTestHelper test, SessionManager manager, Viewer owner, BlockPos camp,
                          GameProfile ownerProfile, List<ItemStack> bag) {
        var current = manager.body(ID).orElseThrow();
        test.assertValueEqual(current.getUUID(), BODY, "Body UUID");
        test.assertValueEqual(current.getHealth(), 7F, "Health");
        checkInventory(test, current, bag);
        test.assertTrue(current.getItemBySlot(EquipmentSlot.HEAD).is(Items.IRON_HELMET)
                && current.getMainHandItem().getDamageValue() == 23, "Equipment changed");
        test.assertValueEqual(additions(owner).size(), 2, "Normal rejoin");
        checkEntry(test, additions(owner).getLast());
        checkSkin(test, current.getGameProfile());
        for (var part : PlayerModelPart.values())
            test.assertTrue(current.isModelPartShown(part), "Missing model part " + part);
        try {
            var late = new Viewer(test, camp.east(2), "LateFox");
            test.assertValueEqual(additions(late).size(), 1, "Late player info");
            checkEntry(test, additions(late).getFirst());
            test.assertTrue(late.additions.stream().anyMatch(entry -> ownerProfile.equals(entry.profile())
                    && !entry.showHat()), "Owner profile or hat changed");
        } catch (ReflectiveOperationException failure) {
            throw new AssertionError(failure);
        }
        manager.leave(ownerProfile.id(), ID);
        manager.join(ownerProfile.id(), ID);
        manager.skins().reset(ID);
        test.startSequence().thenWaitUntil(() -> online(test, manager)).thenExecute(() -> {
            test.assertValueEqual(additions(owner).size(), 3, "Reset admission");
            test.assertTrue(additions(owner).getLast().profile().properties().isEmpty(), "Stale skin after reset");
            checkInventory(test, manager.body(ID).orElseThrow(), bag);
            test.succeed();
        });
    }

    private static void online(GameTestHelper test, SessionManager manager) {
        test.assertValueEqual(manager.state(ID), SessionManager.State.ONLINE, "Waiting for body");
    }

    private static List<ItemStack> inventory(ServerPlayer player) {
        var bag = player.getInventory();
        return IntStream.range(0, bag.getContainerSize()).mapToObj(slot -> bag.getItem(slot).copy()).toList();
    }

    private static void checkInventory(GameTestHelper test, ServerPlayer player, List<ItemStack> expected) {
        var actual = inventory(player);
        test.assertValueEqual(actual.size(), expected.size(), "Inventory size");
        for (int slot = 0; slot < actual.size(); slot++)
            test.assertTrue(ItemStack.matches(actual.get(slot), expected.get(slot)), "Inventory slot " + slot);
    }

    private static List<Entry> additions(Viewer viewer) {
        return viewer.additions.stream().filter(entry -> entry.profileId().equals(BODY)).toList();
    }

    private static void checkEntry(GameTestHelper test, Entry entry) {
        checkSkin(test, entry.profile());
        test.assertTrue(entry.listed(), "Companion missing from player list");
        test.assertTrue(entry.showHat(), "Hat layer disabled in player info");
    }

    private static void checkSkin(GameTestHelper test, GameProfile profile) {
        test.assertValueEqual(profile.id(), BODY, "Wrong UUID");
        test.assertValueEqual(profile.name(), "MB-Fox", "Wrong registered name");
        test.assertTrue(profile.properties().size() == 1 && profile.properties().containsEntry("textures", SKIN),
                "Expected only verified signed textures on MB-Fox after normal rejoin");
    }

    // Only this manager's two external authlib adapters. The server services remain untouched.
    private static void stubSource(SkinService skins) {
        stub(skins, "repository", (proxy, method, args) -> {
            if (!method.getName().equals("findProfileByName") || !args[0].equals("ExampleFox"))
                throw new AssertionError(method);
            return Optional.of(new NameAndId(SOURCE, "ExampleFox"));
        });
        var source = new GameProfile(SOURCE, "ExampleFox", new PropertyMap(ImmutableMultimap.of(
                "textures", SKIN, "extra", new Property("extra", "source-only"))));
        stub(skins, "sessionService", (proxy, method, args) -> switch (method.getName()) {
            case "fetchProfile" -> new ProfileResult(source);
            case "getPackedTextures" -> SKIN;
            case "unpackTextures" -> new MinecraftProfileTextures(
                    new MinecraftProfileTexture(URL, Map.of()), null, null, SignatureState.SIGNED);
            default -> throw new AssertionError(method);
        });
    }

    private static void stub(SkinService skins, String fieldName, InvocationHandler handler) {
        try {
            var field = SkinService.class.getDeclaredField(fieldName);
            field.setAccessible(true);
            field.set(skins, Proxy.newProxyInstance(AppearanceTest.class.getClassLoader(),
                    new Class<?>[]{field.getType()}, handler));
        } catch (ReflectiveOperationException failure) {
            throw new AssertionError(failure);
        }
    }
}
