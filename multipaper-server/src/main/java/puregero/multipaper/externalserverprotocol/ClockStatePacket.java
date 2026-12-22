package puregero.multipaper.externalserverprotocol;

import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.clock.WorldClock;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.craftbukkit.CraftWorld;
import puregero.multipaper.ExternalServerConnection;
import puregero.multipaper.MultiPaper;

/**
 * The whole state of one world clock (time, rate, paused), sent whenever a server changes it: by a command, a plugin
 * or the sleep skip. The receiving servers take it over without sending it on.
 */
public class ClockStatePacket extends ExternalServerPacket {

    private static boolean applying = false;

    private final String world;
    private final String clock;
    private final long totalTicks;
    private final float rate;
    private final boolean paused;

    public ClockStatePacket(ServerLevel level, Holder<WorldClock> clock, long totalTicks, float rate, boolean paused) {
        this.world = level.getWorld().getName();
        this.clock = clock.unwrapKey().orElseThrow().identifier().toString();
        this.totalTicks = totalTicks;
        this.rate = rate;
        this.paused = paused;
    }

    public ClockStatePacket(FriendlyByteBuf in) {
        world = in.readUtf();
        clock = in.readUtf();
        totalTicks = in.readLong();
        rate = in.readFloat();
        paused = in.readBoolean();
    }

    @Override
    public void write(FriendlyByteBuf out) {
        out.writeUtf(world);
        out.writeUtf(clock);
        out.writeLong(totalTicks);
        out.writeFloat(rate);
        out.writeBoolean(paused);
    }

    @Override
    public void handle(ExternalServerConnection connection) {
        MultiPaper.runSync(() -> {
            World bukkitWorld = Bukkit.getWorld(world);
            if (bukkitWorld == null) {
                return;
            }
            ServerLevel level = ((CraftWorld) bukkitWorld).getHandle();
            level.registryAccess().lookupOrThrow(Registries.WORLD_CLOCK)
                    .get(ResourceKey.create(Registries.WORLD_CLOCK, Identifier.parse(clock)))
                    .ifPresent(holder -> {
                        applying = true;
                        try {
                            level.clockManager().multiPaperApply(holder, totalTicks, rate, paused);
                        } finally {
                            applying = false;
                        }
                    });
        });
    }

    /** Called by ServerClockManager after a local change of a clock of a world. */
    public static void onClockChange(ServerLevel level, Holder<WorldClock> clock, long totalTicks, float rate, boolean paused) {
        if (!applying && clock.unwrapKey().isPresent()) {
            MultiPaper.broadcastPacketToExternalServers(new ClockStatePacket(level, clock, totalTicks, rate, paused));
        }
    }
}
