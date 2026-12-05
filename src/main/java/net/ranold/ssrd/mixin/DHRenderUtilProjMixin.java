package net.ranold.ssrd.mixin;

import com.llamalad7.mixinextras.sugar.Local;
import com.seibel.distanthorizons.api.objects.math.DhApiMat4f;
import net.ranold.ssrd.SSRDState;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(targets = "com.seibel.distanthorizons.core.util.RenderUtil", remap = false)
public class DHRenderUtilProjMixin {

    // DH has just built its projection: Minecraft's matrix with DH's own depth row in m22/m23
    // (its near, far, depth direction and range). Keep that depth row, issue 66: Minecraft's near
    // plane of 0.05 ruins LOD depth precision. Take x, y and w from this frame's level projection so
    // view bob and hurt tilt stay aligned, issues 37, 54, 69.
    // first argument read with @Local, not the handler signature: DH 3.4.0 added a parameter
    @Inject(method = "setDhProjectionMatrix", at = @At("RETURN"))
    private static void ssd$useLevelProjection(CallbackInfo ci, @Local(argsOnly = true, ordinal = 0) DhApiMat4f updateMatrix) {
        Matrix4f level = SSRDState.LEVEL_PROJ_MATRIX;
        Matrix4f pure = SSRDState.PURE_PROJ_MATRIX;
        if (level == null || pure == null || pure.m32() == 0.0f) {
            return;
        }

        // DhApiMat4f is row-major: m23 is JOML's m32
        float dh22 = updateMatrix.m22;
        float dh32 = updateMatrix.m23;

        // bob is baked into the level matrix, so m22/m32 cannot be overwritten directly.
        // row2' = a*row2 + b*row3 turns the pure depth row into DH's and stays right with bob
        float a = dh32 / pure.m32();
        float b = a * pure.m22() - dh22;

        Matrix4f out = new Matrix4f(level);
        out.m02(a * level.m02() + b * level.m03());
        out.m12(a * level.m12() + b * level.m13());
        out.m22(a * level.m22() + b * level.m23());
        out.m32(a * level.m32() + b * level.m33());

        updateMatrix.m00 = out.m00(); updateMatrix.m01 = out.m10(); updateMatrix.m02 = out.m20(); updateMatrix.m03 = out.m30();
        updateMatrix.m10 = out.m01(); updateMatrix.m11 = out.m11(); updateMatrix.m12 = out.m21(); updateMatrix.m13 = out.m31();
        updateMatrix.m20 = out.m02(); updateMatrix.m21 = out.m12(); updateMatrix.m22 = out.m22(); updateMatrix.m23 = out.m32();
        updateMatrix.m30 = out.m03(); updateMatrix.m31 = out.m13(); updateMatrix.m32 = out.m23(); updateMatrix.m33 = out.m33();

        // LodDepthGate turns DH depth back into distance with these
        SSRDState.DH_DEPTH_M22 = dh22;
        SSRDState.DH_DEPTH_M32 = dh32;
        SSRDState.DH_DEPTH_VALID = true;
    }
}
