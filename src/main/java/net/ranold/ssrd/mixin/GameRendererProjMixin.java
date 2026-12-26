package net.ranold.ssrd.mixin;

import net.minecraft.client.renderer.GameRenderer;
import net.ranold.ssrd.SSRDState;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(GameRenderer.class)
public class GameRendererProjMixin {

    // only the level projection may become PURE_PROJ_MATRIX: renderLevel also asks for the cull projection
    // (configured fov, not the zoomed one) and the hand projection (Iris draws the hand mid-level)
    @org.spongepowered.asm.mixin.Unique
    private boolean ssd$levelProjNext;

    @Inject(method = "renderLevel", at = @At("HEAD"))
    private void ssd$expectLevelProj(CallbackInfo ci) {
        this.ssd$levelProjNext = true;
        net.ranold.ssrd.client.SubLevelDepth.newFrame();
    }

    @Inject(method = "getProjectionMatrix", at = @At("RETURN"), cancellable = true)
    private void ssd$extendFarPlane(double fov, CallbackInfoReturnable<Matrix4f> cir) {
        Matrix4f proj = cir.getReturnValue();
        float m22 = proj.m22();
        float m32 = proj.m32();
        
        float near = 0.05f;
        float far = 200000.0f;
        
        Matrix4f largeProj = new Matrix4f(proj);
        
        // reverse-Z: m22 near 0
        if (Math.abs(m22) < 0.1f) {
            largeProj.m22(near / (near - far));
            largeProj.m32((far * near) / (far - near));
        } else {
            largeProj.m22(-(far + near) / (far - near));
            largeProj.m32(-(2.0f * far * near) / (far - near));
        }
        
        if (this.ssd$levelProjNext || SSRDState.PURE_PROJ_MATRIX == null) {
            this.ssd$levelProjNext = false;
            SSRDState.PURE_PROJ_MATRIX = new Matrix4f(largeProj);
        }
        cir.setReturnValue(largeProj);
    }

    @Inject(method = "resetProjectionMatrix", at = @At("HEAD"))
    private void ssd$captureLevelProj(Matrix4f matrix, CallbackInfo ci) {
        // perspective m33 ~0, ortho 1. bob + hurt tilt makes m33 slightly nonzero, issue 69
        if (Math.abs(matrix.m33()) < 0.5f) {
            SSRDState.LEVEL_PROJ_MATRIX = new Matrix4f(matrix);
        }
    }
}
