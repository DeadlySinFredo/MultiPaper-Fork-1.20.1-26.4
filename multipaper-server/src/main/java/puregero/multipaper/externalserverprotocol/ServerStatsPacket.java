package puregero.multipaper.externalserverprotocol;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.MinecraftServer;
import org.bukkit.Bukkit;
import org.bukkit.World;
import puregero.multipaper.ExternalServer;
import puregero.multipaper.ExternalServerConnection;
import puregero.multipaper.MultiPaper;

import java.lang.management.ManagementFactory;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** The load of a server, sent to the others once a second for the book of /tps. */
public class ServerStatsPacket extends ExternalServerPacket {

    private static final Map<String, ServerStatsPacket> LATEST = new ConcurrentHashMap<>();

    /** The averages the server software keeps, the last three are 1, 5 and 15 minutes. */
    public final double[] tps;
    public final double mspt;
    public final int players;
    public final int usedMemory;
    public final int maxMemory;
    public final int chunks;
    public final int entities;
    public final long uptimeSeconds;

    /** The load of this server now; main thread only. */
    public ServerStatsPacket() {
        tps = Bukkit.getTPS();
        mspt = Bukkit.getAverageTickTime();
        players = (int) MinecraftServer.getServer().getPlayerList().players.stream().filter(MultiPaper::isRealPlayer).count();
        Runtime runtime = Runtime.getRuntime();
        usedMemory = (int) ((runtime.totalMemory() - runtime.freeMemory()) >> 20);
        maxMemory = (int) (runtime.maxMemory() >> 20);
        int loadedChunks = 0;
        int loadedEntities = 0;
        for (World world : Bukkit.getWorlds()) {
            loadedChunks += world.getChunkCount();
            loadedEntities += world.getEntityCount();
        }
        chunks = loadedChunks;
        entities = loadedEntities;
        uptimeSeconds = ManagementFactory.getRuntimeMXBean().getUptime() / 1000;
    }

    public ServerStatsPacket(FriendlyByteBuf in) {
        tps = new double[in.readUnsignedByte()];
        for (int i = 0; i < tps.length; i++) {
            tps[i] = in.readDouble();
        }
        mspt = in.readDouble();
        players = in.readInt();
        usedMemory = in.readInt();
        maxMemory = in.readInt();
        chunks = in.readInt();
        entities = in.readInt();
        uptimeSeconds = in.readLong();
    }

    @Override
    public void write(FriendlyByteBuf out) {
        out.writeByte(tps.length);
        for (double average : tps) {
            out.writeDouble(average);
        }
        out.writeDouble(mspt);
        out.writeInt(players);
        out.writeInt(usedMemory);
        out.writeInt(maxMemory);
        out.writeInt(chunks);
        out.writeInt(entities);
        out.writeLong(uptimeSeconds);
    }

    @Override
    public void handle(ExternalServerConnection connection) {
        LATEST.put(connection.externalServer.getName(), this);
    }

    public static void broadcast() {
        MultiPaper.broadcastPacketToExternalServers(new ServerStatsPacket());
    }

    /** The load of a server, or null while nothing has arrived from it. */
    public static ServerStatsPacket of(ExternalServer server) {
        return server.isMe() ? new ServerStatsPacket() : LATEST.get(server.getName());
    }
}
