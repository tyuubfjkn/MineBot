package dev.minebot.fixture;

import dev.minebot.DelayedPlanTest;
import dev.minebot.model.IntentInput;
import dev.minebot.model.ModelClient;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Replace only the HTTP boundary, only for the exclusive delayed plan fixture. */
@Mixin(ModelClient.class)
abstract class DelayedModel {
    @Inject(method = "allowed", at = @At("HEAD"), cancellable = true)
    private void allowed(UUID owner, CallbackInfoReturnable<Boolean> result) {
        if (DelayedPlanTest.enabled(owner)) result.setReturnValue(true);
    }

    @Inject(method = "submit", at = @At("HEAD"), cancellable = true)
    private void submit(UUID owner, UUID request, IntentInput input,
                        CallbackInfoReturnable<CompletionStage<String>> result) {
        if (DelayedPlanTest.enabled(owner)) result.setReturnValue(DelayedPlanTest.submit(input));
    }
}
