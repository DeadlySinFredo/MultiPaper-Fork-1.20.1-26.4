package puregero.multipaper;

import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundSectionBlocksUpdatePacket;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * The order of block changes on the link to one other server. The owner of a chunk sends every change it receives back to
 * all servers, the sender included. When we have changed the block again in the meantime, that echo is out of date and must
 * not undo our newer change. So every update has a number, and carries the number of the last update of the other
 * server that was in our world when it was made. Used on the main thread.
 */
public class BlockChangeOrder {

    private record Key(UUID world, BlockPos pos) {}

    private long sent = 0;
    private long applied = 0;
    private final Map<Key, Long> unconfirmed = new LinkedHashMap<>(); // the oldest number comes first

    /** Numbers an update for the other server. If that server owns the chunk, its echo has to confirm the changed blocks. */
    public synchronized long onSend(UUID world, Packet<?> packet, boolean toOwner) {
        sent++;
        if (toOwner) {
            forEachBlock(packet, pos -> {
                Key key = new Key(world, pos.immutable());
                unconfirmed.remove(key);
                unconfirmed.put(key, sent);
            });
        }
        return sent;
    }

    /** The other server's update with this number is in our world now. */
    public synchronized void onApplied(long number) {
        applied = Math.max(applied, number);
    }

    public synchronized long getApplied() {
        return applied;
    }

    /** The other server had our updates up to this number when it made the update that just arrived. */
    public synchronized void onConfirmed(long number) {
        Iterator<Long> iterator = unconfirmed.values().iterator();
        while (iterator.hasNext() && iterator.next() <= number) {
            iterator.remove();
        }
    }

    /** Did we send a change of this block that the other server did not have yet? */
    public synchronized boolean isUnconfirmed(UUID world, BlockPos pos) {
        return !unconfirmed.isEmpty() && unconfirmed.containsKey(new Key(world, pos.immutable()));
    }

    private static void forEachBlock(Packet<?> packet, Consumer<BlockPos> consumer) {
        if (packet instanceof ClientboundBlockUpdatePacket update) {
            consumer.accept(update.getPos());
        } else if (packet instanceof ClientboundSectionBlocksUpdatePacket update) {
            update.runUpdates((pos, state) -> consumer.accept(pos));
        } else if (packet instanceof ClientboundBlockEntityDataPacket update) {
            consumer.accept(update.getPos());
        }
    }
}
