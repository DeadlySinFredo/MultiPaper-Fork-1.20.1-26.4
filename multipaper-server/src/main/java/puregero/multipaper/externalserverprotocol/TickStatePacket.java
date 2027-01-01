package puregero.multipaper.externalserverprotocol;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.ServerTickRateManager;
import puregero.multipaper.ExternalServerConnection;
import puregero.multipaper.MultiPaper;

/**
 * Tick rate, freeze and steps of the {@code /tick} command, sent whenever a server changes them. The receiving servers
 * take them over without sending them on. Sprints: {@link TickSprintPacket}.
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
        MultiPaper.runSync(() -> withoutSending(() -> {
            ServerTickRateManager manager = MinecraftServer.getServer().tickRateManager();
            if (manager.tickrate() != rate) {
                manager.setTickRate(rate);
            }
            // Another server may finish a sprint earlier; this one freezes again at the end of its own
            if (manager.isFrozen() != frozen && !manager.isSprinting()) {
                manager.setFrozen(frozen);
            }
            if (steps > 0) {
                manager.stepGameIfPaused(steps);
            } else {
                manager.stopStepping();
            }
        }));
    }

    static void withoutSending(Runnable change) {
        applying = true;
        try {
            change.run();
        } finally {
            applying = false;
        }
    }

    static boolean isApplying() {
        return applying;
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
