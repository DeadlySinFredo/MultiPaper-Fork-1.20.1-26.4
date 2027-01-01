package puregero.multipaper.externalserverprotocol;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.ServerTickRateManager;
import puregero.multipaper.ExternalServerConnection;
import puregero.multipaper.MultiPaper;

/** {@code /tick sprint}: every server runs the same number of ticks as fast as it can. 0 stops the sprint. */
public class TickSprintPacket extends ExternalServerPacket {

    private final int ticks;

    public TickSprintPacket(int ticks) {
        this.ticks = ticks;
    }

    public TickSprintPacket(FriendlyByteBuf in) {
        ticks = in.readInt();
    }

    @Override
    public void write(FriendlyByteBuf out) {
        out.writeInt(ticks);
    }

    @Override
    public void handle(ExternalServerConnection connection) {
        MultiPaper.runSync(() -> TickStatePacket.withoutSending(() -> {
            ServerTickRateManager manager = MinecraftServer.getServer().tickRateManager();
            if (ticks > 0) {
                manager.requestGameToSprint(ticks);
            } else {
                manager.stopSprinting(null);
            }
        }));
    }

    /** Called by ServerTickRateManager when a sprint starts here, or is stopped before its end (0). */
    public static void onSprint(long ticks) {
        if (!TickStatePacket.isApplying()) {
            MultiPaper.broadcastPacketToExternalServers(new TickSprintPacket((int) ticks));
        }
    }
}
