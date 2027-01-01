package puregero.multipaper;

import com.google.common.io.ByteArrayDataOutput;
import com.google.common.io.ByteStreams;
import io.papermc.paper.configuration.GlobalConfiguration;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.bukkit.ChatColor;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * A server that is told to stop goes on ticking until the proxy has moved its players to other servers. Works with
 * proxies that know the plugin channel of BungeeCord (Velocity does by default) and servers named as in the proxy.
 */
public class PlayerEvacuation {
    private static final Logger LOGGER = LogManager.getLogger(PlayerEvacuation.class.getSimpleName());
    // "docker stop" kills after 10 seconds, saving needs some of them
    private static final long LIMIT = 6000;
    private static final long RETRY = 2500;
    // by then every other server that stops at the same time has said so
    private static final long FIRST = 500;

    private static volatile long start = 0;
    private static long next;

    /** Called by the main loop once the server is to stop: is it worth to go on for the players? */
    public static boolean isMovingPlayers() {
        long now = System.nanoTime() / 1_000_000;
        List<ServerPlayer> players = players();
        if (start == 0) {
            start = now;
            next = now + FIRST;
            if (!canMovePlayers()) return false;
            LOGGER.info("Moving " + players.size() + " players to other servers before stopping");
        }
        // the proxy closes the connection of a moved player when he has arrived
        if (players.isEmpty() && !PlayerHandover.isPending()) return false;
        if (now - start > LIMIT) {
            if (!players.isEmpty()) LOGGER.warn(players.size() + " players could not be moved to another server");
            return false;
        }
        if (now >= next) {
            next = now + RETRY;
            Map<String, Integer> servers = servers();
            if (servers.isEmpty() && !players.isEmpty()) return false;
            for (ServerPlayer player : players) {
                String server = servers.entrySet().stream().min(Comparator.comparingInt(Map.Entry::getValue)).get().getKey();
                servers.merge(server, 1, Integer::sum);
                move(player, server);
            }
        }
        return true;
    }

    /** For the thread that waits for the main loop to end */
    public static boolean isActive() {
        return start != 0 && System.nanoTime() / 1_000_000 - start < LIMIT + 2000;
    }

    public static boolean canMovePlayers() {
        return (GlobalConfiguration.get().proxies.velocity.enabled || GlobalConfiguration.get().proxies.bungeeCord.enabled) && !players().isEmpty() && !servers().isEmpty();
    }

    private static List<ServerPlayer> players() {
        List<ServerPlayer> players = new ArrayList<>(MinecraftServer.getServer().getPlayerList().getPlayers());
        players.removeIf(player -> player instanceof ExternalPlayer);
        return players;
    }

    /** The other running servers and how many players each of them has */
    private static Map<String, Integer> servers() {
        Map<String, Integer> servers = new HashMap<>();
        for (ExternalServer server : MultiPaper.getConnection().getServersMap().values()) {
            if (!server.isMe() && server.isAlive() && server.getConnection() != null) servers.put(server.getName(), 0);
        }
        for (ServerPlayer player : MinecraftServer.getServer().getPlayerList().getPlayers()) {
            if (player instanceof ExternalPlayer external) servers.computeIfPresent(external.externalServerConnection.externalServer.getName(), (name, count) -> count + 1);
        }
        return servers;
    }

    private static void move(ServerPlayer player, String server) {
        player.getBukkitEntity().sendMessage(ChatColor.GOLD + (player.getBukkitEntity().locale().getLanguage().equals("de")
                ? "[MultiPaper] Dieser Server wird beendet, du wechselst zu " + server + "."
                : "[MultiPaper] This server is stopping, you are moved to " + server + "."));
        ByteArrayDataOutput out = ByteStreams.newDataOutput();
        out.writeUTF("Connect");
        out.writeUTF(server);
        byte[] data = out.toByteArray();
        player.connection.send(new net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket(new net.minecraft.network.protocol.common.custom.DiscardedPayload(net.minecraft.resources.Identifier.fromNamespaceAndPath("bungeecord", "main"), data)));
    }
}
