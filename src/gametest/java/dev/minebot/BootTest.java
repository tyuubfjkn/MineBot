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
        assertVersion(test, loader, "minecraft", "26.4");
        assertVersion(test, loader, "fabricloader", "0.20.1");
        assertVersion(test, loader, "fabric-api", "0.169.4+26.4");
        assertVersion(test, loader, "carpet", "26.4.1+v261219");
        test.assertTrue(MineBot.ready(), Component.literal("MineBot did not initialize on the server"));
        test.succeed();
    }

    private static void assertVersion(GameTestHelper test, FabricLoader loader, String mod, String expected) {
        String actual = loader.getModContainer(mod).orElseThrow().getMetadata().getVersion().getFriendlyString();
        test.assertTrue(expected.equals(actual), Component.literal(mod + ": expected " + expected + ", got " + actual));
    }
}
