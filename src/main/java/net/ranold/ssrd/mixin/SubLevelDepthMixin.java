package net.ranold.ssrd.mixin;

import dev.ryanhcode.sable.sublevel.ClientSubLevel;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.ShaderInstance;
import net.ranold.ssrd.client.SubLevelDepth;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** One sub-level's layer draw: own depth buffer when far (SubLevelDepth). Applied only when Sable has this method and field (SSRDMixinPlugin). */
@Mixin(targets = "dev.ryanhcode.sable.sublevel.render.vanilla.VanillaChunkedSubLevelRenderData", remap = false)
public abstract class SubLevelDepthMixin {

    @Shadow @Final private ClientSubLevel subLevel;

    @Inject(method = "renderChunkedSubLevel", at = @At("HEAD"))
    private void ssd$depthBegin(RenderType layer, ShaderInstance shader, Matrix4f modelView, double camX, double camY, double camZ, CallbackInfo ci) {
        SubLevelDepth.begin(this.subLevel, shader);
    }

    @Inject(method = "renderChunkedSubLevel", at = @At("RETURN"))
    private void ssd$depthEnd(RenderType layer, ShaderInstance shader, Matrix4f modelView, double camX, double camY, double camZ, CallbackInfo ci) {
        SubLevelDepth.end(shader);
    }
}
