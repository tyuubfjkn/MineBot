package dev.minebot.compat;

import com.mojang.authlib.GameProfile;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.network.ClientDebugInfo;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.util.ProblemReporter;

final class PlayerApi {
    private PlayerApi() {}

    static boolean hasProblems(ProblemReporter.Collector problems) {
        return problems.hasAnyProblems();
    }

    static CommonListenerCookie cookie(GameProfile profile, ClientInformation options) {
        return new CommonListenerCookie(profile, 0, options, false, new ClientDebugInfo());
    }
}
