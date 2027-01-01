package puregero.multipaper;

import ca.spottedleaf.moonrise.patches.starlight.light.SWMRNibbleArray;
import ca.spottedleaf.moonrise.patches.chunk_system.scheduling.NewChunkHolder;
import io.papermc.paper.util.MCUtil;
import ca.spottedleaf.moonrise.patches.chunk_system.level.entity.ChunkEntitySlices;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundLightUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundSectionBlocksUpdatePacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ImposterProtoChunk;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.lighting.LevelLightEngine;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.bukkit.Bukkit;
import org.bukkit.craftbukkit.CraftWorld;
import puregero.multipaper.externalserverprotocol.SendUpdatePacket;
import puregero.multipaper.mastermessagingprotocol.messages.masterbound.SubscribeChunkMessage;
import puregero.multipaper.mastermessagingprotocol.messages.masterbound.UnsubscribeChunkMessage;
import puregero.multipaper.mastermessagingprotocol.messages.serverbound.BooleanMessageReply;

import javax.annotation.Nullable;
import java.util.BitSet;
import java.util.HashSet;
import java.util.Iterator;
import java.util.UUID;

public class MultiPaperChunkHandler {

    private static final Logger LOGGER = LogManager.getLogger(MultiPaperChunkHandler.class.getSimpleName());

    public static boolean shouldTick(Level level, BlockPos pos) {
        LevelChunk chunk = level.getChunkIfLoaded(pos);
        return MultiPaper.isChunkLocal(chunk);
    }

    public static void onChunkLoad(LevelChunk chunk) {

    }

    public static void onChunkUnload(NewChunkHolder newChunkHolder, @Nullable ChunkAccess chunk, @Nullable ChunkEntitySlices chunkEntitySlices) {
        if (newChunkHolder.hasExternalLockRequest) {
            MultiPaper.unlockChunk(newChunkHolder, chunk, chunkEntitySlices);
        }
        MultiPaper.getConnection().sendAndAwaitReply(new UnsubscribeChunkMessage(newChunkHolder.world.getWorld().getName(), newChunkHolder.chunkX, newChunkHolder.chunkZ), BooleanMessageReply.class).thenRun(() ->
            onChunkUnsubscribed(newChunkHolder.world.getWorld().getName(), newChunkHolder.chunkX, newChunkHolder.chunkZ)
        );
    }

    public static void onChunkUnsubscribed(String world, int cx, int cz) {
        NewChunkHolder holder = MultiPaper.getChunkHolder(world, cx, cz);

        if (holder != null && holder.getCurrentChunk() != null) {
            LOGGER.warn("Chunk " + world + "," + cx + "," + cz + " was unsubscribed from but has a chunk loaded! Resubscribing...");
            MultiPaper.getConnection().send(new SubscribeChunkMessage(world, cx, cz));
        }
    }

    private static final HashSet<BlockEntity> blockEntitiesToBroadcast = new HashSet<>();
    public static void broadcastBlockEntityChange(BlockEntity entity) {
        if (blockUpdateChunk != null) return; // Don't broadcast the update to other servers if we're handling an update
        blockEntitiesToBroadcast.add(entity);
        // Wait a bit as the block entity may get changed multiple times in 1 tick
        MultiPaper.runSync(() -> {
            for (BlockEntity blockEntity : blockEntitiesToBroadcast) {
                if (blockEntity != null && blockEntity.getLevel() != null) {
                    onBlockUpdate(MultiPaper.getChunkHolder(blockEntity.getLevel().getWorld().getName(), blockEntity.getBlockPos()), ClientboundBlockEntityDataPacket.create(blockEntity, BlockEntity::saveWithFullMetadata, false));
                }
            }
            blockEntitiesToBroadcast.clear();
        });
    }

    public static void onBlockUpdate(NewChunkHolder newChunkHolder, Packet<?> packet) {
        if (newChunkHolder == null) {
            // Chunk is still loading
            return;
        }

        ChunkAccess chunk = newChunkHolder.getCurrentChunk();

        if (chunk instanceof ImposterProtoChunk imposterProtoChunk) {
            chunk = imposterProtoChunk.getWrapped();
        }

        if (chunk == null) {
            LOGGER.warn("A " + packet.getClass().getSimpleName() + " occurred on an unloaded chunk " + newChunkHolder);
            return;
        }
        if (blockUpdateChunk == null) { // Don't broadcast the update to other servers if we're handling an update
            for (ExternalServer server : newChunkHolder.externalSubscribers) {
                ExternalServerConnection connection = server.getConnection();
                if (!server.isMe() && connection != null && connection.isOpen()) {
                    long number = connection.blockChangeOrder.onSend(newChunkHolder.world.uuid, packet, server == newChunkHolder.externalOwner);
                    connection.send(new SendUpdatePacket(newChunkHolder.world.uuid, packet, number, connection.blockChangeOrder.getApplied()));
                }
            }
        }
    }

    public static ChunkAccess blockUpdateChunk = null;
    private static NewChunkHolder holder = null;
    public static void handleBlockUpdate(UUID world, Packet<?> packet, int depth, ExternalServerConnection sender) {
        holder = null;
        blockUpdateChunk = null;
        ChunkAccess tempChunk = null;
        CraftWorld bukkitWorld = ((CraftWorld) Bukkit.getWorld(world));
        ServerLevel level = bukkitWorld != null ? bukkitWorld.getHandle() : null;
        if (level == null) {
            return;
        } else if (packet instanceof ClientboundBlockUpdatePacket update) {
            holder = MultiPaper.getChunkHolder(world, update.getPos());
        } else if (packet instanceof ClientboundSectionBlocksUpdatePacket update) {
            update.runUpdates((pos, state) -> {
                if (holder == null) holder = MultiPaper.getChunkHolder(world, pos);
            });
        } else if (packet instanceof ClientboundBlockEntityDataPacket update) {
            holder = MultiPaper.getChunkHolder(world, update.getPos());
        } else if (packet instanceof ClientboundLightUpdatePacket update) {
            holder = MultiPaper.getChunkHolder(world, update.getX(), update.getZ());
        }

        if (holder != null && holder.hasGenerationTask()) {
            holder.onCurrentChunkLoaded().thenRun(() -> {
                if (!Bukkit.isPrimaryThread()) {
                    new Exception("Loaded chunk " + holder.chunkX + "," + holder.chunkZ + ", outside of the main thread! (currentThread=" + Thread.currentThread() + ")").printStackTrace();
                }
                handleBlockUpdate(world, packet, depth, sender);
            });
            return;
        }

        if (holder != null) {
            tempChunk = holder.getCurrentChunk();

            if (tempChunk instanceof ImposterProtoChunk imposterProtoChunk) {
                tempChunk = imposterProtoChunk.getWrapped();
            }
        }

        if (holder != null) {
            // Only send changes we make below to players, not other servers
            holder.vanillaChunkHolder.addChangesToPlayersOnly = true;
        }

        // Set blockUpdateChunk here so that we can broadcast changes beforehand
        blockUpdateChunk = tempChunk;

        if (holder != null && level.getChunkIfLoaded(holder.chunkX, holder.chunkZ) != null) {
            // Chunk is loaded
            if (packet instanceof ClientboundBlockUpdatePacket update) {
                if (!hasNewerOwnChange(update.getPos(), sender)) setBlock(((LevelChunk) blockUpdateChunk), update.getPos(), update.getBlockState());
            } else if (packet instanceof ClientboundSectionBlocksUpdatePacket update) {
                update.runUpdates((pos, state) -> {
                    if (!hasNewerOwnChange(pos, sender)) setBlock(((LevelChunk) blockUpdateChunk), pos, state);
                });
            } else if (packet instanceof ClientboundBlockEntityDataPacket update) {
                BlockEntity existingBlockEntity = blockUpdateChunk.getBlockEntity(update.getPos());
                if (hasNewerOwnChange(update.getPos(), sender)) {
                    // Keep our change, the owner is about to receive it
                } else if (existingBlockEntity != null && existingBlockEntity.minecraftKey.toString().equals(update.getTag().getStringOr("id", ""))) {
                    existingBlockEntity.loadWithComponents(net.minecraft.world.level.storage.TagValueInput.create(net.minecraft.util.ProblemReporter.DISCARDING, net.minecraft.server.MinecraftServer.getServer().registryAccess(), update.getTag()));
                    holder.vanillaChunkHolder.blockChanged(update.getPos());
                } else if (!blockUpdateChunk.getBlockState(update.getPos()).hasBlockEntity() && depth < 1) {
                    MCUtil.scheduleTask(1, () -> handleBlockUpdate(world, packet, depth + 1, sender));
                } else {
                    blockUpdateChunk.removeBlockEntity(update.getPos());
                    blockUpdateChunk.setBlockEntityNbt(update.getTag());
                    blockUpdateChunk.getBlockEntity(update.getPos());
                    holder.vanillaChunkHolder.blockChanged(update.getPos());
                }
            }
        } else if (blockUpdateChunk != null) {
            // Chunk is not loaded
            if (packet instanceof ClientboundBlockUpdatePacket update) {
                setBlockInUnloadedChunk(blockUpdateChunk, update.getPos(), update.getBlockState());
            } else if (packet instanceof ClientboundSectionBlocksUpdatePacket update) {
                update.runUpdates((pos, state) -> {
                    setBlockInUnloadedChunk(blockUpdateChunk, pos, state);
                });
            } else if (packet instanceof ClientboundBlockEntityDataPacket update) {
                blockUpdateChunk.removeBlockEntity(update.getPos());
                if (blockUpdateChunk instanceof LevelChunk levelChunk && levelChunk.blockEntitiesToLoad != null) {
                    levelChunk.blockEntitiesToLoad.add(update.getTag());
                } else {
                    blockUpdateChunk.setBlockEntityNbt(update.getTag());
                    blockUpdateChunk.getBlockEntity(update.getPos());
                }
            } else if (packet instanceof ClientboundLightUpdatePacket update) {
                handleLightUpdatePacket(level, blockUpdateChunk, update);
            }
        }

        if (holder != null) {
            holder.vanillaChunkHolder.addChangesToPlayersOnly = false;
        }

        blockUpdateChunk = null;
    }

    /**
     * The owner of a chunk sends every change it receives back to all servers, the sender included. If we changed the
     * block again in the meantime, that echo is out of date: our change is on its way to the owner (BlockChangeOrder), goes out
     * at the end of this tick, or waits in blockEntitiesToBroadcast.
     */
    private static boolean hasNewerOwnChange(BlockPos pos, ExternalServerConnection sender) {
        if (MultiPaper.isChunkLocal(holder)) return false;
        if (holder.vanillaChunkHolder.hasUnsentChange(pos)) return true;
        if (sender.externalServer != holder.externalOwner) return false;
        if (sender.blockChangeOrder.isUnconfirmed(holder.world.uuid, pos)) return true;
        for (BlockEntity blockEntity : blockEntitiesToBroadcast) {
            if (blockEntity.getLevel() == holder.world && blockEntity.getBlockPos().equals(pos)) return true;
        }
        return false;
    }

    private static void setBlockInUnloadedChunk(ChunkAccess chunk, BlockPos pos, BlockState blockState) {
        if (chunk instanceof LevelChunk levelChunk) {
            levelChunk.setBlockState(pos, blockState, net.minecraft.world.level.block.Block.UPDATE_SKIP_ON_PLACE); // not moving, don't place (1.21.5+ flags)
        } else {
            chunk.setBlockState(pos, blockState, 0);
        }
    }

    private static void setBlock(LevelChunk chunk, BlockPos pos, BlockState blockState) {
        BlockState oldState = chunk.setBlockState(pos, blockState, net.minecraft.world.level.block.Block.UPDATE_SKIP_ON_PLACE); // not moving, don't place (1.21.5+ flags)
        holder.vanillaChunkHolder.blockChanged(pos);

        if (oldState != null && blockState != oldState && (blockState.getLightDampening() != oldState.getLightDampening() || blockState.getLightEmission() != oldState.getLightEmission() || blockState.useShapeForLightOcclusion() || oldState.useShapeForLightOcclusion())) {
            //chunk.level.getProfiler().push("queueCheckLightExternalUpdate"); // MultiPaper - Purpur 1.20.6 has no profiler
            chunk.level.getChunkSource().getLightEngine().checkBlock(pos);
            //chunk.level.getProfiler().pop(); // MultiPaper - Purpur 1.20.6 has no profiler
        }
    }

    // From the client
    private static void handleLightUpdatePacket(ServerLevel level, ChunkAccess chunk, ClientboundLightUpdatePacket packet) {
        int i = packet.getX();
        int j = packet.getZ();
        LevelLightEngine levellightengine = level.getChunkSource().getLightEngine();
        BitSet bitset = packet.getLightData().getSkyYMask();
        BitSet bitset1 = packet.getLightData().getEmptySkyYMask();
        Iterator<byte[]> iterator = packet.getLightData().getSkyUpdates().iterator();
        readSectionList(chunk, i, j, levellightengine, LightLayer.SKY, bitset, bitset1, iterator);
        BitSet bitset2 = packet.getLightData().getBlockYMask();
        BitSet bitset3 = packet.getLightData().getEmptyBlockYMask();
        Iterator<byte[]> iterator1 = packet.getLightData().getBlockUpdates().iterator();
        readSectionList(chunk, i, j, levellightengine, LightLayer.BLOCK, bitset2, bitset3, iterator1);
    }

    // From the client
    private static void readSectionList(ChunkAccess chunk, int i, int j, LevelLightEngine levelLightEngine, LightLayer lightLayer, BitSet bitset2, BitSet bitset3, Iterator<byte[]> iterator1) {
        for(int k = 0; k < levelLightEngine.getLightSectionCount(); ++k) {
            int l = levelLightEngine.getMinLightSection() + k;
            boolean flag = bitset2.get(k);
            boolean flag1 = bitset3.get(k);
            if (flag || flag1) {
                if (lightLayer == LightLayer.BLOCK) {
                    chunk.starlight$getBlockNibbles()[k] = flag ? new SWMRNibbleArray(iterator1.next().clone()) : new SWMRNibbleArray();
                } else if (lightLayer == LightLayer.SKY) {
                    chunk.starlight$getSkyNibbles()[k] = flag ? new SWMRNibbleArray(iterator1.next().clone()) : new SWMRNibbleArray();
                }
            }
        }
    }
}
