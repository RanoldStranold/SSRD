package net.ranold.ssrd.client;

import net.minecraft.client.Minecraft;
import net.ranold.ssrd.Config;

/** Sub-Level Distance max: DH, Voxy or Ecstatic LOD distance, capped by ssrdMaxRenderDistance on remote servers. */
public final class DistanceLimits {

    public record EffectiveMax(int chunks, String source) {}

    private DistanceLimits() {}

    public static EffectiveMax query(int minDistance) {
        int maxDistance = Config.maxPhysicsRenderDistance;
        String source = "Config";

        boolean lodFound = false;
        try {
            if (net.neoforged.fml.loading.LoadingModList.get().getModFileById("distanthorizons") != null) {
                Class<?> delayedClass = Class.forName("com.seibel.distanthorizons.api.DhApi$Delayed");
                Object configs = delayedClass.getField("configs").get(null);
                if (configs != null) {
                    Object graphics = configs.getClass().getMethod("graphics").invoke(configs);
                    Object chunkDist = graphics.getClass().getMethod("chunkRenderDistance").invoke(graphics);
                    maxDistance = (int) chunkDist.getClass().getMethod("getValue").invoke(chunkDist);
                    source = "Distant Horizons";
                    lodFound = true;
                }
            }
        } catch (Throwable ignored) {}

        if (!lodFound) {
            try {
                Class<?> voxyConfigClass = Class.forName("me.cortex.voxy.client.config.VoxyConfig");
                Object voxyConfig = voxyConfigClass.getField("CONFIG").get(null);
                if (voxyConfig != null) {
                    // same formula as voxy's own menu
                    float sectionDist = voxyConfigClass.getField("sectionRenderDistance").getFloat(voxyConfig);
                    maxDistance = Math.round(sectionDist * 16.0f) * 2;
                    source = "Voxy";
                    lodFound = true;
                }
            } catch (Throwable ignored) {}
        }

        if (!lodFound) {
            try {
                // outer edge of Ecstatic's last LOD ring, in chunks
                Class<?> ecstatic = Class.forName("com.angryalchemist.ecstatic.Ecstatic");
                Object rings = ecstatic.getMethod("currentRingConfig", int.class)
                        .invoke(null, Minecraft.getInstance().options.getEffectiveRenderDistance());
                java.lang.reflect.Method outerBoundary = rings.getClass().getMethod("outerBoundary", int.class);
                // last ring is 5 up to 1.4.1, 6 since 1.4.2. throws past the last one
                int outer = (int) outerBoundary.invoke(rings, 5);
                try {
                    for (int ring = 6; ring < 32; ring++) {
                        outer = (int) outerBoundary.invoke(rings, ring);
                    }
                } catch (java.lang.reflect.InvocationTargetException pastLastRing) {}
                maxDistance = outer;
                source = "Ecstatic";
            } catch (Throwable ignored) {}
        }

        // server cap, issue 47. host exempt
        Minecraft mc = Minecraft.getInstance();
        int serverCap = net.ranold.ssrd.ssrd.serverMaxTrackingChunks;
        if (serverCap > 0 && mc.getConnection() != null && !mc.hasSingleplayerServer() && serverCap < maxDistance) {
            maxDistance = serverCap;
            source = "Server";
        }

        return new EffectiveMax(Math.max(minDistance + 1, maxDistance), source);
    }
}
