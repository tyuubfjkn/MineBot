package dev.minebot.preview;

import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.blaze3d.platform.InputConstants;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.commands.ServerPlayerSuggestionContext;
import net.minecraft.server.level.ServerPlayer;

final class CommandProbeApi {
    private CommandProbeApi() {}

    static void tab(ChatScreen chat) {
        chat.keyPressed(new KeyEvent(InputConstants.KEY_TAB, InputConstants.KEYCODE_TAB, 0, false));
    }

    static CompletableFuture<Suggestions> client(ClientPacketListener connection, StringReader input) {
        return connection.commandSuggestions().parse(input, connection.getSuggestionsProvider())
                .computeSuggestions(input.getTotalLength());
    }

    static CompletableFuture<Suggestions> server(ServerPlayer actor, StringReader input) {
        return actor.level().getServer().getCommands().suggestionBox()
                .parse(input, new ServerPlayerSuggestionContext(actor)).computeSuggestions();
    }
}
