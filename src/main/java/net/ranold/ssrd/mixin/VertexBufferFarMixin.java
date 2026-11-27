package net.ranold.ssrd.mixin;

import com.mojang.blaze3d.vertex.VertexBuffer;
import net.minecraft.client.renderer.ShaderInstance;
import net.ranold.ssrd.client.ShaderFar;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Single-block sub-levels under a shaderpack: lift the pack's "far" between the shader apply and the draw. */
@Mixin(VertexBuffer.class)
public class VertexBufferFarMixin {

    @Unique
    private static int ssd$farLocation = -1;

    // after apply(): Iris uploads "far" again in every apply
    @Inject(method = "_drawWithShader", at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/vertex/VertexBuffer;draw()V"))
    private void ssd$liftFar(Matrix4f modelView, Matrix4f projection, ShaderInstance shader, CallbackInfo ci) {
        if (ShaderFar.inSingleBlockDraw) {
            ssd$farLocation = ShaderFar.lift(shader);
        }
    }

    @Inject(method = "_drawWithShader", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/ShaderInstance;clear()V"))
    private void ssd$restoreFar(Matrix4f modelView, Matrix4f projection, ShaderInstance shader, CallbackInfo ci) {
        if (ssd$farLocation >= 0) {
            ShaderFar.restore(shader, ssd$farLocation);
            ssd$farLocation = -1;
        }
    }
}
