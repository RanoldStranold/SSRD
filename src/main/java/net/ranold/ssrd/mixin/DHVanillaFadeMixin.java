package net.ranold.ssrd.mixin;

import net.ranold.ssrd.client.LodDepthGate;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Keeps far sub-levels out of DH's vanilla fade (SINGLE_PASS and DOUBLE_PASS). Applied only when the target exists. */
// DH's shared jar renames its common classes per loader: NeoForge loads the _neoforge copy
@Mixin(targets = {
        "com.seibel.distanthorizons.common.render.openGl.postProcessing.fade.GlVanillaFadeRenderer_neoforge",
        "com.seibel.distanthorizons.common.render.openGl.postProcessing.fade.GlVanillaFadeRenderer"
}, remap = false)
public class DHVanillaFadeMixin {
    @Inject(method = "render", at = @At("HEAD"))
    private void ssrd$shieldFarSubLevels(CallbackInfo ci) {
        LodDepthGate.shieldBegin();
    }

    @Inject(method = "render", at = @At("RETURN"))
    private void ssrd$restoreDepth(CallbackInfo ci) {
        LodDepthGate.shieldEnd();
    }
}
