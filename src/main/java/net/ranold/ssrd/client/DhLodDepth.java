package net.ranold.ssrd.client;

import com.seibel.distanthorizons.api.DhApi;
import com.seibel.distanthorizons.api.enums.rendering.EDhApiRenderPass;
import com.seibel.distanthorizons.api.methods.events.abstractEvents.DhApiBeforeRenderPassEvent;
import com.seibel.distanthorizons.api.methods.events.sharedParameterObjects.DhApiEventParam;
import com.seibel.distanthorizons.api.methods.events.sharedParameterObjects.DhApiRenderParam;

/** DH LOD depth for LodDepthGate. Uses DH API classes directly: only touch when DH is loaded. */
final class DhLodDepth {
    // set when DH starts its LOD pass in the main view, cleared each frame
    static boolean fresh;
    // clip planes of that pass. with a shaderpack Iris builds its LOD projection from these, not from DH's matrix
    static float near;
    static float far;

    private static boolean bound;

    private DhLodDepth() {
    }

    static void bind() {
        if (bound) {
            return;
        }
        bound = true;
        DhApi.events.bind(DhApiBeforeRenderPassEvent.class, new DhApiBeforeRenderPassEvent() {
            @Override
            public void beforeRender(DhApiEventParam<DhApiRenderParam> event) {
                // OPAQUE with a shaderpack, OPAQUE_AND_TRANSPARENT without
                if (event.value.renderPass != EDhApiRenderPass.TRANSPARENT && !IrisAccess.shadowPass()) {
                    near = event.value.nearClipPlane;
                    far = event.value.farClipPlane;
                    fresh = true;
                }
            }
        });
    }

    /** True while Iris draws LODs through the pack: Iris sets this flag only then. */
    static boolean drawnThroughPack() {
        return DhApi.Delayed.renderProxy != null && DhApi.Delayed.renderProxy.getDeferTransparentRendering();
    }

    /** GL id of DH's depth texture, 0 when unavailable. */
    static int depthTexture() {
        if (DhApi.Delayed.renderProxy == null) {
            return 0;
        }
        var result = DhApi.Delayed.renderProxy.getDhDepthTextureId();
        return result.success && result.payload != null ? result.payload : 0;
    }
}
