package dev.minebot.preview;

import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.suggestion.Suggestions;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.server.level.ServerPlayer;

final class CommandProbeApi {
    private CommandProbeApi() {}

    static CompletableFuture<Suggestions> client(ClientPacketListener connection, StringReader input) {
        var commands = connection.getCommands();
        return commands.getCompletionSuggestions(commands.parse(input, connection.getSuggestionsProvider()),
                input.getTotalLength());
    }

    static CompletableFuture<Suggestions> server(ServerPlayer actor, StringReader input) {
        var commands = actor.level().getServer().getCommands().getDispatcher();
        return commands.getCompletionSuggestions(commands.parse(input, actor.createCommandSourceStack()));
    }
}
