package puregero.multipaper;

import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.util.ReferenceCountUtil;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import puregero.multipaper.externalserverprotocol.PlayerHandoverPacket;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * A proxy logs a player in on the new server before it leaves the old one. The new server asks the old one to save and
 * remove the player and waits for that. The old connection stays open without a player until the proxy closes it, a
 * proxy would take a closed one for a crash. Everything here runs on the main thread.
 */
public class PlayerHandover {
    private static final long ASK_LIMIT = 5000;
    private static final long CLOSE_LIMIT = 10000;
    private static final long DONE = Long.MIN_VALUE;

    /** Set by the write of the player's data that comes with his removal */
    static volatile CompletableFuture<Void> lastWrite = CompletableFuture.completedFuture(null);

    private static final Map<UUID, Long> asked = new HashMap<>();
    private static final Map<Connection, Long> released = new HashMap<>();

    /** Does the login of this player have to wait for the server that still has him? */
    public static boolean isWaiting(UUID uuid) {
        long now = System.nanoTime() / 1_000_000;
        asked.values().removeIf(time -> time != DONE && now - time > 2 * ASK_LIMIT);
        Long since = asked.get(uuid);
        if (since != null) {
            if (since != DONE && now - since <= ASK_LIMIT) return true;
            // done, or the limit is over: then the login is refused, as the player is still there
            asked.remove(uuid);
            return false;
        }
        if (!(MinecraftServer.getServer().getPlayerList().getPlayer(uuid) instanceof ExternalPlayer player) || !player.externalServerConnection.isOpen()) {
            return false;
        }
        asked.put(uuid, now);
        player.externalServerConnection.send(new PlayerHandoverPacket(uuid, false));
        return true;
    }

    public static void done(UUID uuid) {
        asked.replace(uuid, DONE);
    }

    public static void release(UUID uuid, ExternalServerConnection to) {
        ServerPlayer player = MinecraftServer.getServer().getPlayerList().getPlayer(uuid);
        if (player != null && !(player instanceof ExternalPlayer)) {
            Connection connection = player.connection.connection;
            connection.released = true;
            released.put(connection, System.nanoTime() / 1_000_000);
            connection.channel.pipeline().addBefore("packet_handler", "multipaper_released", new ChannelInboundHandlerAdapter() {
                @Override
                public void channelRead(ChannelHandlerContext ctx, Object message) {
                    ReferenceCountUtil.release(message);
                }
            });
            player.connection.onDisconnect(new net.minecraft.network.DisconnectionDetails(Component.translatable("multiplayer.disconnect.duplicate_login")));
        }
        // the new server must read what was just saved
        lastWrite.thenRun(() -> to.send(new PlayerHandoverPacket(uuid, true)));
    }

    /** Called instead of the connection's own tick */
    public static void tick(Connection connection) {
        Long since = released.get(connection);
        if (since == null || System.nanoTime() / 1_000_000 - since > CLOSE_LIMIT) {
            connection.channel.close();
        }
    }

    /** Has the proxy still to close connections of players who were handed over? */
    static boolean isPending() {
        released.keySet().removeIf(connection -> !connection.isConnected());
        return !released.isEmpty();
    }
}
