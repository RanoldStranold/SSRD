package net.ranold.ssrd.mixin;

import com.seibel.distanthorizons.common.render.openGl.glObject.shader.GlShader;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = GlShader.class, remap = false)
public abstract class DHShaderSourceMixin {

    @Inject(method = "loadFile", at = @At("RETURN"), cancellable = true)
    private static void ssd$injectDepthOutput(String path, boolean absolute, CallbackInfoReturnable<String> cir) {
        if (path != null && path.contains("vanilla_fade")) {
            String source = cir.getReturnValue();

            if (source != null && source.contains("fragColor = mix(combinedMcDhColor, dhColor, fadeStep);")) {
                // skip DH fade where vanilla fragment is closer, keeps far sublevels visible
                String injected = source.replace(
                    "fragColor = mix(combinedMcDhColor, dhColor, fadeStep);",
                    "float dhDist = length(dhVertexWorldPos.xzy);\n" +
                    "        if (mcFragmentDistance < dhDist - 2.0) {\n" +
                    "            fadeStep = 0.0;\n" +
                    "        }\n" +
                    "        fragColor = mix(combinedMcDhColor, dhColor, fadeStep);"
                );
                cir.setReturnValue(injected);
            }
        }
    }
}