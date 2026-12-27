package dev.minebot.compat;

import com.mojang.authlib.GameProfile;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.util.ProblemReporter;

final class PlayerApi {
    private PlayerApi() {}

    static boolean hasProblems(ProblemReporter.Collector problems) {
        return !problems.isEmpty();
    }

    static CommonListenerCookie cookie(GameProfile profile, ClientInformation options) {
        return new CommonListenerCookie(profile, 0, options, false);
    }
}
