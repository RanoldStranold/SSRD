package net.ranold.ssrd.mixin;

import net.minecraft.client.renderer.LevelRenderer;
import net.ranold.ssrd.client.LodDepthGate;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// priority below Iris (1000): Iris copies depth and runs the pack's deferred passes at this same constant
@Mixin(value = LevelRenderer.class, priority = 900)
public abstract class LevelRendererGateMixin {

    @Inject(method = "renderLevel", at = @At("HEAD"))
    private void ssd$lodGateFrameStart(CallbackInfo ci) {
        LodDepthGate.frameStart();
    }

    // end of the opaque phase, both graphics paths
    @Inject(method = "renderLevel", at = @At(value = "CONSTANT", args = "stringValue=translucent"))
    private void ssd$closeLodGate(CallbackInfo ci) {
        LodDepthGate.end();
    }
}
