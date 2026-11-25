package dev.pluginsync.loader.forge;

import dev.pluginsync.core.config.ClientConfig;
import dev.pluginsync.core.sync.SyncStatus;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.TextComponent;
import net.minecraftforge.client.event.ScreenEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;

/**
 * Adds a "Check for Updates" / "Sync Updates" button to the title screen, directly above
 * {@link SyncStatusOverlay}'s status line, so a player can trigger a sync manually without
 * relaunching the game - including when {@link ClientConfig#enabled()} has automatic sync on
 * launch turned off. Hidden entirely when the mod isn't configured with a server to sync against,
 * since there would be nothing for it to do.
 */
public final class TitleScreenSyncButton {

    private static final int BUTTON_WIDTH = 150;
    private static final int BUTTON_HEIGHT = 20;
    private static final int RIGHT_MARGIN = 2;
    /** SyncStatusOverlay's text sits at {@code height - 20}; leave a small gap above it. */
    private static final int BOTTOM_OFFSET = 20 + 4 + BUTTON_HEIGHT;

    private static final int TOP_MARGIN = 2;

    @SubscribeEvent
    public void onScreenInit(ScreenEvent.InitScreenEvent.Post event) {
        if (!(event.getScreen() instanceof TitleScreen screen)) {
            return;
        }
        ClientConfig config = ClientSyncManager.loadConfigForEditing();
        if (!config.isConfigured()) {
            return;
        }

        // Screen.init() re-runs every time this screen becomes active (including returning here
        // from the sync screen), so reading SyncStatus fresh each time keeps the label honest
        // without needing to track and update a live widget reference.
        boolean pending = SyncStatus.get().state() == SyncStatus.State.RESTART_REQUIRED;
        Component label = new TextComponent(pending ? "Sync Updates" : "Check for Updates");

        int x = screen.width - BUTTON_WIDTH - RIGHT_MARGIN;
        int y = screen.height - BOTTOM_OFFSET;
        if (overlapsVanillaMenu(screen, x, y)) {
            // Small GUIs (e.g. the default 854x480 window at auto scale = 427x240) put the bottom-
            // right slot right on top of vanilla's Quit/Accessibility row, and vanilla's buttons are
            // earlier in children(), so a click there would quit the game instead of syncing. The
            // top-right corner is empty on the vanilla title screen.
            y = TOP_MARGIN;
        }
        event.addListener(new Button(x, y, BUTTON_WIDTH, BUTTON_HEIGHT, label,
                button -> Minecraft.getInstance().setScreen(new SyncProgressScreen(config, screen))));
    }

    /**
     * Whether a button at (x, y) would intersect vanilla 1.18.2's main-menu column: TitleScreen.init
     * lays it out from {@code height / 4 + 48} down to the Options/Quit row at {@code + 84} (20 tall),
     * spanning {@code width / 2 - 100} to the accessibility button's right edge at {@code width / 2 + 124}.
     */
    private static boolean overlapsVanillaMenu(TitleScreen screen, int x, int y) {
        int menuTop = screen.height / 4 + 48;
        int menuBottom = menuTop + 84 + 20;
        int menuLeft = screen.width / 2 - 100;
        int menuRight = screen.width / 2 + 124;
        return x < menuRight && x + BUTTON_WIDTH > menuLeft && y < menuBottom && y + BUTTON_HEIGHT > menuTop;
    }
}
