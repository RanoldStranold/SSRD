package net.ranold.ssrd.client;

import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.Component;
import net.minecraft.ChatFormatting;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;

/** On-screen warning when SSRDMixinPlugin switched DH hooks off. Sodium's console box, chat if that is unreachable. */
public final class DhHookWarning {
    private static final String DH_VERSION = System.getProperty("ssrd.dhHooksOff");
    private static final double SECONDS = 20.0;
    private static boolean shown = false;
    private static boolean chatPending = false;

    private DhHookWarning() {}

    public static boolean active() {
        return DH_VERSION != null;
    }

    private static String text() {
        // no list (test switch -Dssrd.dhHooksOff=x): name both
        return text(DH_VERSION, System.getProperty("ssrd.dhHooksOffList", "projection,fade"));
    }

    static String text(String dhVersion, String list) {
        String ssrdVersion = net.neoforged.fml.ModList.get().getModContainerById("ssrd")
                .map(c -> c.getModInfo().getVersion().toString()).orElse("?");
        boolean projection = list.contains("projection");
        boolean fade = list.contains("fade");
        String disabled = projection && fade
                ? I18n.get("ssrd.warning.both", I18n.get("ssrd.warning.hook.projection"), I18n.get("ssrd.warning.hook.fade"))
                : I18n.get(projection ? "ssrd.warning.hook.projection" : "ssrd.warning.hook.fade");
        return I18n.get("ssrd.warning.dh_hooks_off", dhVersion, ssrdVersion, disabled);
    }

    public static void onScreenInit(ScreenEvent.Init.Post event) {
        if (shown || !active() || !(event.getScreen() instanceof TitleScreen)) {
            return;
        }
        shown = true;
        chatPending = !logToSodiumConsole(text());
    }

    public static void onLoggingIn(ClientPlayerNetworkEvent.LoggingIn event) {
        if (!active() || (shown && !chatPending)) {
            return;
        }
        shown = true;
        chatPending = false;
        toChat(event.getPlayer(), text());
    }

    static void toChat(net.minecraft.world.entity.player.Player player, String message) {
        player.displayClientMessage(Component.literal(message).withStyle(ChatFormatting.YELLOW), false);
    }

    // Console is Sodium internal (not API), so reflection; false sends the warning to chat instead
    static boolean logToSodiumConsole(String message) {
        try {
            Class<?> console = Class.forName("net.caffeinemc.mods.sodium.client.console.Console");
            Class<?> sink = Class.forName("net.caffeinemc.mods.sodium.client.console.ConsoleSink");
            @SuppressWarnings({"unchecked", "rawtypes"})
            Object warn = Enum.valueOf((Class) Class.forName("net.caffeinemc.mods.sodium.client.console.message.MessageLevel"), "WARN");
            Object instance = console.getMethod("instance").invoke(null);
            sink.getMethod("logMessage", warn.getClass(), String.class, boolean.class, double.class)
                    .invoke(instance, warn, message, false, SECONDS);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }
}
