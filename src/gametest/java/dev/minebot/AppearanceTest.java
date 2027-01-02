package dev.minebot;

import com.google.common.collect.ImmutableMultimap;
import com.mojang.authlib.GameProfile;
import com.mojang.authlib.SignatureState;
import com.mojang.authlib.minecraft.MinecraftProfileTexture;
import com.mojang.authlib.minecraft.MinecraftProfileTextures;
import com.mojang.authlib.properties.Property;
import com.mojang.authlib.properties.PropertyMap;
import dev.minebot.OverheadTest.Viewer;
import dev.minebot.bot.BotId;
import dev.minebot.bot.SessionManager;
import dev.minebot.skin.SkinAuth;
import dev.minebot.skin.SkinService;
import java.io.IOException;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.stream.IntStream;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.CommandSource;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket.Entry;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.PlayerModelPart;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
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
            gameModes(test, manager, owner);
            test.succeed();
        });
    }

    private static void gameModes(GameTestHelper test, SessionManager manager, Viewer owner) {
        var output = new StringBuilder();
        var choices = new ArrayList<String>();
        var console = test.getLevel().getServer().createCommandSourceStack().withPosition(owner.player.position())
                .withSource(new CommandSource() {
                    public boolean acceptsSuccess() { return true; }
                    public boolean acceptsFailure() { return true; }
                    public boolean shouldInformAdmins() { return false; }
                    public void sendSystemMessage(Component text) {
                        output.append(text.getString());
                        collectChoices(text, choices);
                    }
                });
        var body = manager.body(ID).orElseThrow();
        rename(test, manager, owner, "ModeFox");
        owner.fixture.awaitProfiles();
        for (var mode : List.of("creative", "adventure", "survival")) {
            execute(owner.player.createCommandSourceStack(), mode + " ModeFox");
            test.assertValueEqual(body.gameMode(), GameType.SURVIVAL, "Unauthorized " + mode);
        }
        execute(console, "creative ModeFox");
        test.assertValueEqual(body.gameMode(), GameType.CREATIVE, "Display alias " + output);
        execute(console, "adventure @a[name=ModeFox]");
        test.assertValueEqual(body.gameMode(), GameType.CREATIVE, "Selector rewritten as alias");
        execute(console, "adventure @e");
        test.assertValueEqual(body.gameMode(), GameType.CREATIVE, "Non-player selector accepted");
        execute(console, "adventure \"ModeFox\" KeeperFox");
        test.assertValueEqual(body.gameMode(), GameType.CREATIVE, "Extra argument accepted");
        execute(owner.player.createCommandSourceStack(), "survival " + BODY);
        test.assertValueEqual(body.gameMode(), GameType.CREATIVE, "Unauthorized UUID mutation");
        execute(console, "spectator ModeFox");
        test.assertValueEqual(body.gameMode(), GameType.CREATIVE, "Spectator from creative");
        execute(console, "adventure " + BODY);
        test.assertValueEqual(body.gameMode(), GameType.ADVENTURE, "UUID");
        execute(console, "spectator " + BODY);
        test.assertValueEqual(body.gameMode(), GameType.ADVENTURE, "Spectator from adventure");
        execute(console, "survival MB-Fox");
        test.assertValueEqual(body.gameMode(), GameType.SURVIVAL, "Profile name");
        execute(console, "creative KeeperFox ");
        execute(console, "creative \"ModeFox\" ");
        test.assertValueEqual(body.gameMode(), owner.player.gameMode(), "Trailing space changed parser semantics");
        execute(console, "survival KeeperFox");
        execute(console, "creative \"ModeFox\"");
        test.assertValueEqual(body.gameMode(), GameType.CREATIVE, "Quoted alias " + output);
        execute(console, "survival ModeFox");
        output.setLength(0);
        execute(console, "spectator ModeFox");
        test.assertTrue(!body.isSpectator() && output.toString().contains("伙伴不能进入旁观模式"), "Rejection " + output);
        output.setLength(0);
        execute(console, "spectator @a[distance=..5]");
        test.assertTrue(owner.player.isSpectator() && !body.isSpectator() && output.toString().contains("跳过 1"),
                "Mixed selector " + output);
        execute(console, "survival KeeperFox");
        test.assertValueEqual(owner.player.gameMode(), GameType.SURVIVAL, "Player name");
        rename(test, manager, owner, "KeeperFox");
        owner.fixture.awaitProfiles();
        var suggestions = GameTestCommands.suggestions(owner.player, "gamemode creative Keeper").getList();
        test.assertTrue(suggestions.stream().anyMatch(s -> s.getText().equals(BODY.toString())
                && s.getTooltip() != null && s.getTooltip().getString().contains("KeeperFox")),
                "Missing named, unambiguous Tab choice");
        output.setLength(0);
        execute(console, "creative KeeperFox");
        test.assertTrue(owner.player.gameMode() == GameType.SURVIVAL && body.gameMode() == GameType.SURVIVAL
                && output.toString().contains("重名"), "Ambiguous name " + output);
        test.assertTrue(choices.contains("/gamemode creative " + BODY)
                && choices.contains("/gamemode creative " + owner.player.getUUID()), "Missing UUID choices " + choices);
        execute(console, "creative " + BODY);
        test.assertTrue(owner.player.gameMode() == GameType.SURVIVAL && body.gameMode() == GameType.CREATIVE,
                "UUID did not resolve name collision");
        execute(console, "adventure " + owner.player.getUUID());
        test.assertTrue(owner.player.gameMode() == GameType.ADVENTURE && body.gameMode() == GameType.CREATIVE,
                "UUID choice for a human also changed the companion");
        execute(console, "survival " + owner.player.getUUID());
    }

    private static void collectChoices(Component text, List<String> choices) {
        if (text.getStyle().getClickEvent() instanceof ClickEvent.SuggestCommand event)
            choices.add(event.command());
        text.getSiblings().forEach(child -> collectChoices(child, choices));
    }

    private static void rename(GameTestHelper test, SessionManager manager, Viewer owner, String alias) {
        try {
            manager.registry().save(owner.player.getUUID(), ID, alias, null);
        } catch (IllegalArgumentException error) {
            test.fail("Fixture alias " + alias + " " + error.getMessage());
        }
    }

    private static void execute(CommandSourceStack source, String args) {
        source.getServer().getCommands().performPrefixedCommand(source, "gamemode " + args);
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

    // Replace only this manager's authlib access, leaving server services untouched.
    private static void stubSource(SkinService skins) {
        var source = new GameProfile(SOURCE, "ExampleFox", new PropertyMap(ImmutableMultimap.of(
                "textures", SKIN, "extra", new Property("extra", "source-only"))));
        stub(skins, "sessionService", (proxy, method, args) -> switch (method.getName()) {
            case "findProfileByName" -> {
                if (!args[0].equals("ExampleFox")) throw new AssertionError(method);
                yield Optional.of(new SkinAuth.Source(SOURCE, "ExampleFox"));
            }
            case "fetchProfile" -> {
                if (!args[0].equals(SOURCE) || !Boolean.TRUE.equals(args[1])) throw new AssertionError(method);
                yield source;
            }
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
