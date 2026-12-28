package net.ranold.ssrd.mixin;

import net.ranold.ssrd.SSRDState;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Ecstatic draws its LODs after everything else with the normal depth test, but with its own far plane.
 * Give it Minecraft's depth row so LOD depth and sub-level depth mean the same distance. issue 67
 */
@Mixin(targets = "com.angryalchemist.ecstatic.render.LodFarPlaneProjection", remap = false)
public class EcstaticProjectionMixin {

    @Inject(method = "withExtendedFarPlane", at = @At("RETURN"), require = 0)
    private static void ssd$matchMinecraftDepth(Matrix4f source, float farPlaneBlocks, CallbackInfoReturnable<Matrix4f> cir) {
        Matrix4f pure = SSRDState.PURE_PROJ_MATRIX;
        Matrix4f lod = cir.getReturnValue();
        if (pure != null && lod != null) {
            // depth row from the matrix's own w row: since 1.4.2 it carries view bob and hurt tilt
            float a = -pure.m22();
            lod.m02(a * lod.m03());
            lod.m12(a * lod.m13());
            lod.m22(a * lod.m23());
            lod.m32(a * lod.m33() + pure.m32());
        }
    }
}
