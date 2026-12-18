package puregero.multipaper;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import puregero.multipaper.config.MultiPaperConfiguration;

import java.util.Iterator;
import java.util.LinkedList;
import java.util.Queue;

public class MultiPaperInactiveTracker {
    private final ServerLevel level;
    private final Queue<Entity> entitiesToSendChangesThisTick = new LinkedList<>();

    public MultiPaperInactiveTracker(ServerLevel level) {
        this.level = level;
    }

    public void track(Entity entity) {
        if (MultiPaperConfiguration.get().optimizations.ticksPerInactiveEntityTracking > 1 && !entity.sendChangesThisTick && entity.moonrise$getTrackedEntity() != null) {
            entity.sendChangesThisTick = true;
            entitiesToSendChangesThisTick.add(entity);
        }
    }

    public boolean tick() {
        int tickCount = level.getServer().getTickCount();
        if (MultiPaperConfiguration.get().optimizations.ticksPerInactiveEntityTracking > 1 && tickCount % MultiPaperConfiguration.get().optimizations.ticksPerInactiveEntityTracking != 0) {
            try {
                Iterator<Entity> iterator = entitiesToSendChangesThisTick.iterator();
                while (iterator.hasNext()) {
                    Entity entity = iterator.next();

                    if (entity.moonrise$getTrackedEntity() == null) {
                        entity.sendChangesThisTick = false;
                        iterator.remove();
                        continue;
                    }

                    final int nextChange = entity.moonrise$getTrackedEntity().serverEntity.updateInterval.nextInterval(entity.moonrise$getTrackedEntity().serverEntity.lastChangesSent); // 26.3: update intervals are objects, NEVER gives 0
                    if (nextChange != 0 && tickCount >= nextChange) {
                        entity.moonrise$getTrackedEntity().serverEntity.lastChangesSent = tickCount;
                        ((ca.spottedleaf.moonrise.patches.entity_tracker.EntityTrackerTrackedEntity) entity.moonrise$getTrackedEntity()).moonrise$tick(level.moonrise$getNearbyPlayers().getChunk(entity.chunkPosition()));
                        entity.moonrise$getTrackedEntity().serverEntity.sendChanges();
                        entity.sendChangesThisTick = false;
                        iterator.remove();
                    }
                }
            } finally {
            }
            return true;
        }

        return false;
    }
}
