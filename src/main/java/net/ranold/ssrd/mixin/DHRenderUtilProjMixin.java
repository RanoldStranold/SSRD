package net.ranold.ssrd.mixin;

import com.seibel.distanthorizons.api.objects.math.DhApiMat4f;
import net.ranold.ssrd.DHDepth;
import net.ranold.ssrd.SSRDState;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(targets = "com.seibel.distanthorizons.core.util.RenderUtil", remap = false)
public class DHRenderUtilProjMixin {

    @Inject(method = "setDhProjectionMatrix", at = @At("HEAD"), cancellable = true)
    private static void ssd$forceMcProjMatrix(DhApiMat4f updateMatrix, DhApiMat4f mcProjMat, CallbackInfo ci) {
        Matrix4f live = SSRDState.LEVEL_PROJ_MATRIX;
        if (live != null) {
            Matrix4f out = new Matrix4f(live);
            ssd$matchDhDepthDirection(out);

            updateMatrix.m00 = out.m00(); updateMatrix.m01 = out.m10(); updateMatrix.m02 = out.m20(); updateMatrix.m03 = out.m30();
            updateMatrix.m10 = out.m01(); updateMatrix.m11 = out.m11(); updateMatrix.m12 = out.m21(); updateMatrix.m13 = out.m31();
            updateMatrix.m20 = out.m02(); updateMatrix.m21 = out.m12(); updateMatrix.m22 = out.m22(); updateMatrix.m23 = out.m32();
            updateMatrix.m30 = out.m03(); updateMatrix.m31 = out.m13(); updateMatrix.m32 = out.m23(); updateMatrix.m33 = out.m33();
        } else {
            updateMatrix.set(mcProjMat);
        }
        ci.cancel();
    }

    private static void ssd$matchDhDepthDirection(Matrix4f projection) {
        String dhDirection = DHDepth.depthDirection();
        if (dhDirection == null) {
            return;
        }

        Matrix4f pure = SSRDState.PURE_PROJ_MATRIX != null ? SSRDState.PURE_PROJ_MATRIX : projection;
        boolean mcReverseZ = Math.abs(pure.m22()) < 0.1f;
        boolean dhReverseZ = DHDepth.REVERSE_Z.equals(dhDirection);
        if (mcReverseZ == dhReverseZ) {
            return;
        }

        if (DHDepth.NEG_ONE_TO_POS_ONE.equals(DHDepth.depthRange())) {
            projection.m02(-projection.m02());
            projection.m12(-projection.m12());
            projection.m22(-projection.m22());
            projection.m32(-projection.m32());
        } else {
            projection.m02(projection.m03() - projection.m02());
            projection.m12(projection.m13() - projection.m12());
            projection.m22(projection.m23() - projection.m22());
            projection.m32(projection.m33() - projection.m32());
        }
    }
}
