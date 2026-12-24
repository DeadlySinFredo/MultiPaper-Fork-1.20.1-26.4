package puregero.multipaper.externalserverprotocol;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.ServerTickRateManager;
import puregero.multipaper.ExternalServerConnection;
import puregero.multipaper.MultiPaper;

/**
 * Tick rate, freeze and steps of the {@code /tick} command, sent whenever a server changes them. The receiving servers
 * take them over without sending them on. A sprint stays on the server it was started on.
 */
public class TickStatePacket extends ExternalServerPacket {

    private static boolean applying = false;

    private final float rate;
    private final boolean frozen;
    private final int steps;

    public TickStatePacket(ServerTickRateManager manager) {
        this.rate = manager.tickrate();
        this.frozen = manager.isFrozen();
        this.steps = manager.frozenTicksToRun();
    }

    public TickStatePacket(FriendlyByteBuf in) {
        rate = in.readFloat();
        frozen = in.readBoolean();
        steps = in.readInt();
    }

    @Override
    public void write(FriendlyByteBuf out) {
        out.writeFloat(rate);
        out.writeBoolean(frozen);
        out.writeInt(steps);
    }

    @Override
    public void handle(ExternalServerConnection connection) {
        MultiPaper.runSync(() -> {
            ServerTickRateManager manager = MinecraftServer.getServer().tickRateManager();
            applying = true;
            try {
                if (manager.tickrate() != rate) {
                    manager.setTickRate(rate);
                }
                if (manager.isFrozen() != frozen) {
                    manager.setFrozen(frozen);
                }
                if (steps > 0) {
                    manager.stepGameIfPaused(steps);
                } else {
                    manager.stopStepping();
                }
            } finally {
                applying = false;
            }
        });
    }

    /** Called by ServerTickRateManager after a change on this server. */
    public static void onChange(ServerTickRateManager manager) {
        if (!applying && !manager.isSprinting()) {
            MultiPaper.broadcastPacketToExternalServers(new TickStatePacket(manager));
        }
    }

    /** A server that has just connected runs at the default rate. */
    public static void sendTo(ExternalServerConnection connection) {
        ServerTickRateManager manager = MinecraftServer.getServer().tickRateManager();
        if (manager.tickrate() != 20.0F || manager.isFrozen()) {
            connection.send(new TickStatePacket(manager));
        }
    }
}
