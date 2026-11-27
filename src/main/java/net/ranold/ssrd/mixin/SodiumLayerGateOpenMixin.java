package net.ranold.ssrd.mixin;

import net.caffeinemc.mods.sodium.client.render.SodiumWorldRenderer;
import net.caffeinemc.mods.sodium.client.render.chunk.ChunkRenderMatrices;
import net.minecraft.client.renderer.RenderType;
import net.ranold.ssrd.client.LodDepthGate;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// priority below Sable's (1000): this TAIL runs before Sable's, which draws the sub-levels
@Mixin(value = SodiumWorldRenderer.class, remap = false, priority = 900)
public class SodiumLayerGateOpenMixin {

    @Inject(method = "drawChunkLayer", at = @At("TAIL"))
    private void ssd$openLodGate(RenderType renderLayer, ChunkRenderMatrices matrices, double x, double y, double z, CallbackInfo ci) {
        // solid: stays open through the opaque phase, closed in LevelRendererGateMixin
        if (renderLayer == RenderType.solid() || renderLayer == RenderType.translucent()) {
            LodDepthGate.begin();
        }
    }
}
