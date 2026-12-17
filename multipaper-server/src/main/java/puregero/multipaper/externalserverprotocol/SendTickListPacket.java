package puregero.multipaper.externalserverprotocol;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.ticks.LevelChunkTicks;
import net.minecraft.world.ticks.ProtoChunkTicks;
import com.mojang.serialization.Codec;
import net.minecraft.world.ticks.SavedTick;
import java.util.List;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.bukkit.Bukkit;
import org.bukkit.craftbukkit.CraftWorld;
import puregero.multipaper.ExternalServerConnection;
import puregero.multipaper.MultiPaper;

import java.io.IOException;

public class SendTickListPacket extends ExternalServerPacket {

    private static final Logger LOGGER = LogManager.getLogger(SendTickListPacket.class.getSimpleName());

    private static final Codec<List<SavedTick<Block>>> BLOCK_TICKS_CODEC = SavedTick.codec(BuiltInRegistries.BLOCK.byNameCodec()).listOf();
    private static final Codec<List<SavedTick<Fluid>>> FLUID_TICKS_CODEC = SavedTick.codec(BuiltInRegistries.FLUID.byNameCodec()).listOf();

    private final String world;
    private final int cx;
    private final int cz;
    private final CompoundTag tag;

    public SendTickListPacket(LevelChunk chunk) {
        this.world = chunk.level.levelStorageAccess.getLevelId();
        this.cx = chunk.locX;
        this.cz = chunk.locZ;

        tag = new CompoundTag();
        tag.store("block_ticks", BLOCK_TICKS_CODEC, chunk.blockTicks.pack(chunk.level.getLevelData().getGameTime()));
        tag.store("fluid_ticks", FLUID_TICKS_CODEC, chunk.fluidTicks.pack(chunk.level.getLevelData().getGameTime()));
    }

    public SendTickListPacket(FriendlyByteBuf in) {
        this.world = in.readUtf();
        this.cx = in.readInt();
        this.cz = in.readInt();

        byte[] data = in.readByteArray();
        try {
            tag = MultiPaper.nbtFromBytes(data);
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    @Override
    public void write(FriendlyByteBuf out) {
        out.writeUtf(world);
        out.writeInt(cx);
        out.writeInt(cz);

        try {
            byte[] data = MultiPaper.nbtToBytes(tag);

            out.writeByteArray(data);
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    private List<SavedTick<Block>> blockTickList() {
        return tag.read("block_ticks", BLOCK_TICKS_CODEC).orElse(List.of());
    }

    private List<SavedTick<Fluid>> fluidTickList() {
        return tag.read("fluid_ticks", FLUID_TICKS_CODEC).orElse(List.of());
    }

    @Override
    public void handle(ExternalServerConnection connection) {
        MultiPaper.runSync(() -> {
            CraftWorld bukkitWorld = ((CraftWorld) Bukkit.getWorld(world));
            ServerLevel level = bukkitWorld != null ? bukkitWorld.getHandle() : null;
            ChunkAccess chunk = MultiPaper.getChunkAccess(world, cx, cz);
            if (level != null && level.getChunkIfLoaded(cx, cz) != null) {
                long now = level.getLevelData().getGameTime();

                LevelChunkTicks<Block> blockTicks = new LevelChunkTicks<>(blockTickList());
                blockTicks.unpack(now);
                blockTicks.removeIf(scheduled -> {
                    level.getBlockTicks().schedule(scheduled);
                    return true;
                });

                LevelChunkTicks<Fluid> fluidTicks = new LevelChunkTicks<>(fluidTickList());
                fluidTicks.unpack(now);
                fluidTicks.removeIf(scheduled -> {
                    level.getFluidTicks().schedule(scheduled);
                    return true;
                });
            } else if (chunk instanceof LevelChunk levelChunk) {
                levelChunk.unregisterTickContainerFromLevel(level);
                levelChunk.blockTicks = new LevelChunkTicks<>(blockTickList());
                levelChunk.fluidTicks = new LevelChunkTicks<>(fluidTickList());
                levelChunk.unpackTicks(level.getLevelData().getGameTime());
                if (levelChunk.loaded) levelChunk.registerTickContainerInLevel(level);
            } else if (chunk instanceof ProtoChunk protoChunk) {
                protoChunk.blockTicks = ProtoChunkTicks.load(blockTickList());
                protoChunk.fluidTicks = ProtoChunkTicks.load(fluidTickList());
            } else {
                LOGGER.warn("Received tick lists for an unloaded chunk " + world + "," + cx + "," + cz);
            }
        });
    }
}
