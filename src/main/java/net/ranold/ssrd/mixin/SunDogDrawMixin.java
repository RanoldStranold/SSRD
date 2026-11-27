package net.ranold.ssrd.mixin;

import com.mojang.blaze3d.vertex.VertexBuffer;
import net.minecraft.client.renderer.ShaderInstance;
import net.ranold.ssrd.SSRDState;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * No Man's Land sun dog, issue 16. Its shader reads distance from ProjMat assuming a pure perspective
 * matrix; view bob in the projection plus SSRD's far plane flips the sign and hides it while walking.
 * Hand it the pure projection and move the bob into the model-view. Same screen positions.
 * Only applied when No Man's Land is loaded (SSRDMixinPlugin).
 */
@Mixin(VertexBuffer.class)
public class SunDogDrawMixin {

    // after setDefaultUniforms, before apply() uploads them
    @Inject(method = "_drawWithShader", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/ShaderInstance;apply()V"))
    private void ssd$pureSunDogProjection(Matrix4f modelView, Matrix4f projection, ShaderInstance shader, CallbackInfo ci) {
        if (!"nomansland:sun_dog".equals(shader.getName())) {
            return;
        }
        Matrix4f pure = SSRDState.PURE_PROJ_MATRIX;
        if (pure == null || shader.MODEL_VIEW_MATRIX == null || shader.PROJECTION_MATRIX == null) {
            return;
        }
        Matrix4f movedModelView = new Matrix4f(pure).invert().mul(projection).mul(modelView);
        shader.MODEL_VIEW_MATRIX.set(movedModelView);
        shader.PROJECTION_MATRIX.set(pure);
    }
}
