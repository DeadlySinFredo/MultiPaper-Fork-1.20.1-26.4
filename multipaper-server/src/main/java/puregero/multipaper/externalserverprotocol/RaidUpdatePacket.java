package puregero.multipaper.externalserverprotocol;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.server.MinecraftServer;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.raid.Raid;
import net.minecraft.world.level.ChunkPos;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.craftbukkit.CraftWorld;
import puregero.multipaper.ExternalServerConnection;
import puregero.multipaper.MultiPaper;

import java.io.IOException;

public class RaidUpdatePacket extends ExternalServerPacket {
    private final String world;
    private final byte[] data;

    public RaidUpdatePacket(Raid raid) {
        this.world = findWorldName(raid);

        CompoundTag tag = (CompoundTag) Raid.MAP_CODEC.codec().encodeStart(NbtOps.INSTANCE, raid).getOrThrow();
        tag.putInt("Id", raid.idOrNegativeOne);

        try {
            this.data = MultiPaper.nbtToBytes(tag);
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    // Raid no longer knows its level, so find the level that holds it (null if not registered yet)
    private static String findWorldName(Raid raid) {
        for (ServerLevel level : MinecraftServer.getServer().getAllLevels()) {
            if (level.getRaids().raidMap.get(raid.idOrNegativeOne) == raid) {
                return level.getWorld().getName();
            }
        }
        return null;
    }

    public RaidUpdatePacket(FriendlyByteBuf in) {
        this.world = in.readUtf();
        this.data = in.readByteArray();
    }

    @Override
    public void write(FriendlyByteBuf out) {
        out.writeUtf(world);
        out.writeByteArray(data);
    }

    public static void broadcastUpdate(Raid raid) {
        // A raid that is not in a level's raidMap yet cannot be assigned to a world; the next update syncs it
        if (findWorldName(raid) == null) return;
        MultiPaper.broadcastPacketToExternalServers(new RaidUpdatePacket(raid));
    }

    @Override
    public void handle(ExternalServerConnection connection) {
        MultiPaper.runSync(() -> {
            try {
                World bukkitWorld = Bukkit.getWorld(world);

                if (bukkitWorld instanceof CraftWorld craftWorld) {
                    ServerLevel level = craftWorld.getHandle();
                    CompoundTag tag = MultiPaper.nbtFromBytes(data);
                    int id = tag.getIntOr("Id", 0);
                    Raid received = Raid.MAP_CODEC.codec().parse(NbtOps.INSTANCE, tag).getOrThrow();

                    Raid raid = level.getRaids().raidMap.get(id);
                    if (raid == null) {
                        raid = received;
                        raid.idOrNegativeOne = id;
                    } else {
                        raid.load(received);
                    }

                    level.getRaids().raidMap.put(id, raid);

                    if (!raid.isStopped()) {
                        level.getRaids().chunkToRaidIdMap.put(ChunkPos.asLong(raid.getCenter()), id);
                    }
                }
            } catch (IOException e) {
                e.printStackTrace();
            }
        });
    }
}
