package dev.pluginsync.loader.forge;

import net.minecraft.ChatFormatting;
import net.minecraft.Util;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.TextComponent;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.network.ConnectionData;
import net.minecraftforge.network.NetworkHooks;

/**
 * Tells a player who joined without this mod where to get it: a chat line with a clickable link to
 * the install page {@code ClientInstallBundle} serves. Server-side only - registered from
 * {@link ServerLifecycleHandler} once the sync endpoint is actually up, so the link always works.
 *
 * <p>"Without this mod" is read from the mod list the client sent in Forge's login handshake, which
 * Forge keeps on the connection. A vanilla client sends none ({@code null} connection data), which
 * correctly counts as not having it. This deliberately adds no network channel of its own: a channel
 * would make Forge reject clients that lack the mod, and those are exactly the players to reach.
 */
final class JoinInstallPrompt {

    private final String serverName;
    private final String pageUrl;

    JoinInstallPrompt(String serverName, String pageUrl) {
        this.serverName = serverName;
        this.pageUrl = pageUrl;
    }

    @SubscribeEvent
    public void onPlayerLoggedIn(PlayerEvent.PlayerLoggedInEvent event) {
        if (!(event.getPlayer() instanceof ServerPlayer player)) {
            return;
        }
        ConnectionData data = NetworkHooks.getConnectionData(player.connection.connection);
        if (data != null && data.getModList().contains(PluginSyncForge.MOD_ID)) {
            return;
        }
        player.sendMessage(message(), Util.NIL_UUID);
    }

    private MutableComponent message() {
        String who = serverName.isBlank() ? "This server" : serverName;
        MutableComponent link = new TextComponent("[Install Syncificator]").setStyle(Style.EMPTY
                .withColor(ChatFormatting.AQUA)
                .withUnderlined(true)
                .withClickEvent(new ClickEvent(ClickEvent.Action.OPEN_URL, pageUrl))
                .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, new TextComponent(pageUrl))));
        return new TextComponent(who + " can keep your mods in sync for you automatically. ")
                .withStyle(ChatFormatting.GOLD)
                .append(link);
    }
}
