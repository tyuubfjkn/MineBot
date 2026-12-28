package dev.minebot.preview;

import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.suggestion.Suggestions;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.commands.ServerPlayerSuggestionContext;
import net.minecraft.server.level.ServerPlayer;

final class CommandProbeApi {
    private CommandProbeApi() {}

    static CompletableFuture<Suggestions> client(ClientPacketListener connection, StringReader input) {
        return connection.commandSuggestions().parse(input, connection.getSuggestionsProvider())
                .computeSuggestions(input.getTotalLength());
    }

    static CompletableFuture<Suggestions> server(ServerPlayer actor, StringReader input) {
        return actor.level().getServer().getCommands().suggestionBox()
                .parse(input, new ServerPlayerSuggestionContext(actor)).computeSuggestions();
    }
}
