package puregero.multipaper.externalserverprotocol;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import net.minecraft.network.ConnectionProtocol;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.game.*;
import net.minecraft.server.level.ServerLevel;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import puregero.multipaper.ExternalServerConnection;
import puregero.multipaper.MultiPaper;
import puregero.multipaper.MultiPaperChunkHandler;
import puregero.multipaper.MultiPaperWorldBorderHandler;

import java.util.UUID;

public class SendUpdatePacket extends ExternalServerPacket {

    private static final Logger LOGGER = LogManager.getLogger(SendUpdatePacket.class.getSimpleName());

    private final UUID world;
    private final Packet<?> packet;
    private final long number; // see BlockChangeOrder, 0 if the order does not matter
    private final long applied;

    public SendUpdatePacket(ServerLevel level, Packet<?> packet) {
        this(level.uuid, packet);
    }

    public SendUpdatePacket(UUID world, Packet<?> packet) {
        this(world, packet, 0, 0);
    }

    public SendUpdatePacket(UUID world, Packet<?> packet, long number, long applied) {
        this.world = world;
        this.packet = packet;
        this.number = number;
        this.applied = applied;
    }

    public SendUpdatePacket(FriendlyByteBuf in) {
        world = in.readUUID();
        number = in.readVarLong();
        applied = in.readVarLong();

        byte[] bytes = in.readByteArray();
        ByteBuf buf = Unpooled.wrappedBuffer(bytes);
        FriendlyByteBuf friendlyByteBuf = new FriendlyByteBuf(buf);
        friendlyByteBuf.maxNbtSize = Long.MAX_VALUE;
        packet = puregero.multipaper.MultiPaperPacketCodec.readClientbound(friendlyByteBuf); // MultiPaper - 1.20.5 packet codecs
    }

    @Override
    public void write(FriendlyByteBuf out) {
        out.writeUUID(world);
        out.writeVarLong(number);
        out.writeVarLong(applied);

        ByteBuf buf = Unpooled.buffer();
        FriendlyByteBuf friendlyByteBuf = new FriendlyByteBuf(buf);
        puregero.multipaper.MultiPaperPacketCodec.writeClientbound(friendlyByteBuf, packet); // MultiPaper - 1.20.5 packet codecs
        out.writeByteArray(buf.array());
    }

    @Override
    public void handle(ExternalServerConnection connection) {
        if (packet instanceof ClientboundBlockUpdatePacket || packet instanceof ClientboundSectionBlocksUpdatePacket || packet instanceof ClientboundLightUpdatePacket || packet instanceof ClientboundBlockEntityDataPacket) {
            MultiPaper.runSync(() -> {
                connection.blockChangeOrder.onConfirmed(applied);
                MultiPaperChunkHandler.handleBlockUpdate(world, packet, 0, connection);
                connection.blockChangeOrder.onApplied(number);
            });
        } else if (packet instanceof ClientboundSetBorderSizePacket || packet instanceof ClientboundSetBorderLerpSizePacket || packet instanceof ClientboundSetBorderCenterPacket || packet instanceof ClientboundSetBorderWarningDelayPacket || packet instanceof ClientboundSetBorderWarningDistancePacket) {
            MultiPaper.runSync(() -> MultiPaperWorldBorderHandler.handle(world, packet));
        } else {
            LOGGER.warn("Unhandled update packet of type " + packet.getClass().getSimpleName());
        }
    }
}
