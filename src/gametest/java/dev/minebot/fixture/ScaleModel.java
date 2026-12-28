package dev.minebot.fixture;

import dev.minebot.ScaleTest;
import dev.minebot.model.AgentDecision;
import dev.minebot.model.ModelClient;
import dev.minebot.model.WorldSummary;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Only intercept the disabled client belonging to the isolated benchmark. */
@Mixin(ModelClient.class)
abstract class ScaleModel {
    @Inject(method = "available", at = @At("HEAD"), cancellable = true)
    private void available(CallbackInfoReturnable<Boolean> result) {
        if (ScaleTest.forClient(this) != null) result.setReturnValue(true);
    }

    @Inject(method = "allowed", at = @At("HEAD"), cancellable = true)
    private void allowed(UUID owner, CallbackInfoReturnable<Boolean> result) {
        var trial = ScaleTest.forClient(this);
        if (trial != null) result.setReturnValue(trial.owns(owner));
    }

    @Inject(method = "decide", at = @At("HEAD"), cancellable = true)
    private void decide(UUID owner, UUID request, WorldSummary summary,
                        CallbackInfoReturnable<CompletableFuture<AgentDecision>> result) {
        var trial = ScaleTest.forClient(this);
        if (trial != null) result.setReturnValue(trial.decide(owner, summary));
    }
}
