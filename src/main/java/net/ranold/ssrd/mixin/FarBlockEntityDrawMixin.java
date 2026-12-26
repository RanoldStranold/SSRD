package net.ranold.ssrd.mixin;

import net.minecraft.client.renderer.LevelRenderer;
import net.ranold.ssrd.client.FarBlockEntities;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Far block entities drawn after vanilla's block entity flushes, before block breaking overlays. */
@Mixin(LevelRenderer.class)
public class FarBlockEntityDrawMixin {

    @Inject(method = "renderLevel", at = @At(value = "INVOKE_STRING",
            target = "Lnet/minecraft/util/profiling/ProfilerFiller;popPush(Ljava/lang/String;)V", args = "ldc=destroyProgress"))
    private void ssd$drawFarBlockEntities(CallbackInfo ci) {
        FarBlockEntities.draw();
    }
}
