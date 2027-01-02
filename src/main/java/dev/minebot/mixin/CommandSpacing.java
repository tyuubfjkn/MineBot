package dev.minebot.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import com.mojang.brigadier.tree.CommandNode;
import dev.minebot.command.Order;
import java.util.concurrent.CompletableFuture;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Keep the original packet, body and suggestion offsets intact. Only move the cursor over separators. */
@Mixin(value = CommandDispatcher.class, remap = false)
abstract class CommandSpacing {
    @WrapOperation(method = "parseNodes", at = @At(value = "INVOKE",
            target = "Lcom/mojang/brigadier/StringReader;skip()V"))
    private void minebot$separator(StringReader reader, Operation<Void> original) {
        original.call(reader);
        String input = reader.getString();
        if (!input.startsWith("minebot ") && !input.startsWith("/minebot ")) return;
        while (reader.canRead() && reader.peek() == ' ') reader.skip();
    }

    @WrapOperation(method = "getCompletionSuggestions(Lcom/mojang/brigadier/ParseResults;I)Ljava/util/concurrent/CompletableFuture;",
            at = @At(value = "INVOKE", target = "Lcom/mojang/brigadier/tree/CommandNode;listSuggestions("
                    + "Lcom/mojang/brigadier/context/CommandContext;Lcom/mojang/brigadier/suggestion/SuggestionsBuilder;)"
                    + "Ljava/util/concurrent/CompletableFuture;"))
    private <S> CompletableFuture<Suggestions> minebot$prefix(CommandNode<S> node, CommandContext<S> context,
            SuggestionsBuilder builder, Operation<CompletableFuture<Suggestions>> original) {
        String input = builder.getInput();
        if (input.startsWith("minebot ") || input.startsWith("/minebot ")) {
            int offset = builder.getStart();
            while (offset < input.length() && input.charAt(offset) == ' ') offset++;
            if (offset != builder.getStart()) builder = builder.createOffset(offset);
            if (Order.hiddenAlias(input, offset, node.getName())) return Suggestions.empty();
        }
        return original.call(node, context, builder);
    }
}
