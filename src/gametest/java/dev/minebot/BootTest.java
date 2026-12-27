package dev.minebot;

import net.fabricmc.api.EnvType;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;

public final class BootTest {
    @GameTest
    public void serverOnlyBoot(GameTestHelper test) {
        FabricLoader loader = FabricLoader.getInstance();
        test.assertTrue(loader.getEnvironmentType() == EnvType.SERVER, Component.literal("Expected a dedicated server"));
        assertVersion(test, loader, "minecraft");
        assertVersion(test, loader, "fabricloader");
        assertVersion(test, loader, "fabric-api");
        assertVersion(test, loader, "carpet");
        assertVersion(test, loader, "minebot");
        test.assertTrue(MineBot.ready(), Component.literal("MineBot did not initialize on the server"));
        test.succeed();
    }

    private static void assertVersion(GameTestHelper test, FabricLoader loader, String mod) {
        String expected = System.getProperty("minebot.expected." + mod);
        String actual = loader.getModContainer(mod).orElseThrow().getMetadata().getVersion().getFriendlyString();
        test.assertTrue(actual.equals(expected), Component.literal(mod + ": expected " + expected + ", got " + actual));
    }
}
