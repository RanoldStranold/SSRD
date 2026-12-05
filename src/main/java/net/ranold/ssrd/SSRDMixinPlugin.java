package net.ranold.ssrd;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.FMLEnvironment;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

import java.util.List;
import java.util.Set;

public class SSRDMixinPlugin implements IMixinConfigPlugin {
    private static boolean isDHLoaded = false;
    private static boolean isVoxyLoaded = false;
    private static boolean dhProjectionTargetPresent = false;
    private static boolean dhShaderTargetPresent = false;
    private static boolean dhFadeTargetPresent = false;
    private static String dhVersion = "unknown";
    private static boolean ecstaticTargetPresent = false;
    private static boolean noMansLandLoaded = false;

    @Override
    public void onLoad(String mixinPackage) {
        ClassLoader loader = this.getClass().getClassLoader();

        try {
            Class.forName("com.seibel.distanthorizons.api.DhApi", false, loader);
            isDHLoaded = true;
        } catch (ClassNotFoundException e) {
            isDHLoaded = false;
        }

        try {
            Class.forName("me.cortex.voxy.Voxy", false, loader);
            isVoxyLoaded = true;
        } catch (ClassNotFoundException e) {
            isVoxyLoaded = false;
        }

        // resource lookup, not Class.forName: loading a mixin target early breaks its mixin
        ecstaticTargetPresent = loader.getResource("com/angryalchemist/ecstatic/render/LodFarPlaneProjection.class") != null;
        noMansLandLoaded = loader.getResource("com/farcr/nomansland/client/renderer/SunDogRenderer.class") != null;

        if (isDHLoaded) {
            dhVersion = readDhVersion(loader);
            // exact known signatures only (tested); anything else turns the hook off and DhHookWarning tells the player
            String mat = "Lcom/seibel/distanthorizons/api/objects/math/DhApiMat4f;";
            String renderUtil = "com/seibel/distanthorizons/core/util/RenderUtil";
            dhProjectionTargetPresent = hasMethod(loader, renderUtil, "setDhProjectionMatrix",
                    "(" + mat + mat + ")V") // DH 3.3.x
                    || hasMethod(loader, renderUtil, "setDhProjectionMatrix",
                    "(" + mat + mat + "Lcom/seibel/distanthorizons/api/interfaces/render/renderDef/AbstractDhApiRenderDefinition;)V"); // DH 3.4.0
            dhShaderTargetPresent = hasMethod(loader,
                    "com/seibel/distanthorizons/common/render/openGl/glObject/shader/GlShader",
                    "loadFile",
                    "(Ljava/lang/String;Z)Ljava/lang/String;");
            String fade = "com/seibel/distanthorizons/common/render/openGl/postProcessing/fade/GlVanillaFadeRenderer";
            String fadeOld = "(Lcom/seibel/distanthorizons/core/render/RenderParams;)V"; // DH 3.3.x
            String fadeNew = "(Lcom/seibel/distanthorizons/api/methods/events/sharedParameterObjects/DhApiRenderParam;)V"; // DH 3.4.0
            dhFadeTargetPresent = hasMethod(loader, fade + "_neoforge", "render", fadeOld)
                    || hasMethod(loader, fade + "_neoforge", "render", fadeNew)
                    || hasMethod(loader, fade, "render", fadeOld)
                    || hasMethod(loader, fade, "render", fadeNew);

            // read on the client by DhHookWarning (system properties: this plugin may sit in another class loader)
            if (!dhProjectionTargetPresent || !dhFadeTargetPresent) {
                System.setProperty("ssrd.dhHooksOff", dhVersion);
                System.setProperty("ssrd.dhHooksOffList",
                        (dhProjectionTargetPresent ? "" : "projection,") + (dhFadeTargetPresent ? "" : "fade"));
            }
            if (!dhProjectionTargetPresent || !dhShaderTargetPresent || !dhFadeTargetPresent) {
                warn("SSRD: Distant Horizons " + dhVersion + " does not expose the render hooks SSRD patches"
                        + " (projection=" + dhProjectionTargetPresent + ", shader=" + dhShaderTargetPresent
                        + ", fade=" + dhFadeTargetPresent + ")."
                        + " Those integrations are disabled; SSRD will run without them.");
            }
        }
    }

    private static String readDhVersion(ClassLoader loader) {
        ClassNode node = readClass(loader, "com/seibel/distanthorizons/coreapi/ModInfo");
        if (node == null || node.fields == null) {
            return "unknown";
        }

        Object version = null;
        Object apiMajor = null;
        Object apiMinor = null;
        for (org.objectweb.asm.tree.FieldNode field : node.fields) {
            if ("VERSION".equals(field.name)) {
                version = field.value;
            } else if ("API_MAJOR_VERSION".equals(field.name)) {
                apiMajor = field.value;
            } else if ("API_MINOR_VERSION".equals(field.name)) {
                apiMinor = field.value;
            }
        }

        if (version == null) {
            return "unknown";
        }
        return version + " (API " + apiMajor + "." + apiMinor + ")";
    }

    private static boolean hasMethod(ClassLoader loader, String ownerInternalName, String methodName, String descriptor) {
        ClassNode node = readClass(loader, ownerInternalName);
        if (node == null || node.methods == null) {
            return false;
        }
        for (org.objectweb.asm.tree.MethodNode method : node.methods) {
            if (methodName.equals(method.name) && descriptor.equals(method.desc)) {
                return true;
            }
        }
        return false;
    }

    private static ClassNode readClass(ClassLoader loader, String internalName) {
        try (java.io.InputStream stream = loader.getResourceAsStream(internalName + ".class")) {
            if (stream == null) {
                return null;
            }
            ClassNode node = new ClassNode();
            new org.objectweb.asm.ClassReader(stream).accept(node, org.objectweb.asm.ClassReader.SKIP_CODE);
            return node;
        } catch (Throwable t) {
            return null;
        }
    }

    private static void warn(String message) {
        try {
            org.apache.logging.log4j.LogManager.getLogger("SSRD").warn(message);
        } catch (Throwable t) {
            System.out.println(message);
        }
    }

    @Override
    public String getRefMapperConfig() {
        return null;
    }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        if (mixinClassName.endsWith("DHRenderUtilProjMixin")) {
            return isDHLoaded && dhProjectionTargetPresent;
        }

        if (mixinClassName.endsWith("DHShaderSourceMixin")) {
            return isDHLoaded && dhShaderTargetPresent;
        }

        if (mixinClassName.endsWith("DHVanillaFadeMixin")) {
            return isDHLoaded && dhFadeTargetPresent && FMLEnvironment.dist != Dist.DEDICATED_SERVER;
        }

        if (mixinClassName.endsWith("EcstaticProjectionMixin")) {
            return ecstaticTargetPresent;
        }

        if (mixinClassName.endsWith("SunDogDrawMixin")) {
            return noMansLandLoaded;
        }

        if (mixinClassName.contains("DH") || mixinClassName.contains("DistantHorizons")) {
            if (!isDHLoaded) {
                return false;
            }
        }

        if (FMLEnvironment.dist == Dist.DEDICATED_SERVER) {
            if (mixinClassName.contains("client") ||
                mixinClassName.contains("Viewport") ||
                mixinClassName.contains("Sodium") ||
                mixinClassName.contains("LevelRenderer") ||
                mixinClassName.contains("GameRenderer") ||
                mixinClassName.contains("VanillaDispatcher") ||
                mixinClassName.contains("EntityRenderDispatcher") ||
                mixinClassName.contains("BlockEntityRenderer") ||
                mixinClassName.contains("OcclusionCuller")) {
                return false;
            }
        }
        return true;
    }

    @Override
    public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {
    }

    @Override
    public List<String> getMixins() {
        return null;
    }

    @Override
    public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
    }

    @Override
    public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
    }
}
