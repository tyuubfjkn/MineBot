package dev.minebot.fixture;

import dev.minebot.DelayedPlanTest;
import dev.minebot.fixtures.EnglishCases;
import dev.minebot.model.IntentInput;
import dev.minebot.model.AgentDecision;
import dev.minebot.model.WorldSummary;
import dev.minebot.model.ModelClient;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CompletableFuture;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Replace only the model boundary for enrolled synthetic owners. */
@Mixin(ModelClient.class)
abstract class DelayedModel {
    @Inject(method = "allowed", at = @At("HEAD"), cancellable = true)
    private void allowed(UUID owner, CallbackInfoReturnable<Boolean> result) {
        if (DelayedPlanTest.enabled(owner) || EnglishCases.forOwner(owner) != null) result.setReturnValue(true);
    }

    @Inject(method = "submit", at = @At("HEAD"), cancellable = true)
    private void submit(UUID owner, UUID request, IntentInput input,
                        CallbackInfoReturnable<CompletionStage<String>> result) {
        if (DelayedPlanTest.enabled(owner)) result.setReturnValue(DelayedPlanTest.submit(input));
    }

    @Inject(method = "available", at = @At("HEAD"), cancellable = true)
    private void available(CallbackInfoReturnable<Boolean> result) {
        if (EnglishCases.enrolled()) result.setReturnValue(true);
    }

    @Inject(method = "decide", at = @At("HEAD"), cancellable = true)
    private void decide(UUID owner, UUID request, WorldSummary summary,
                        CallbackInfoReturnable<CompletableFuture<AgentDecision>> result) {
        var trip = EnglishCases.forOwner(owner);
        if (trip != null) result.setReturnValue(trip.decide(summary));
    }
}
