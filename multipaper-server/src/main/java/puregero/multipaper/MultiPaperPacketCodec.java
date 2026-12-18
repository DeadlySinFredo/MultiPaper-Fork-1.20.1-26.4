package puregero.multipaper;

import io.netty.buffer.ByteBuf;
import net.minecraft.network.ProtocolInfo;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.GameProtocols;
import net.minecraft.network.protocol.game.ServerGamePacketListener;
import net.minecraft.server.MinecraftServer;

/**
 * Encodes and decodes vanilla play packets (id + payload) for forwarding between servers.
 * Replaces the ConnectionProtocol packet id lookups that 1.20.5 removed.
 */
public final class MultiPaperPacketCodec {

    private static volatile ProtocolInfo<ClientGamePacketListener> clientbound;
    private static volatile ProtocolInfo<ServerGamePacketListener> serverbound;

    private MultiPaperPacketCodec() {
    }

    private static ProtocolInfo<ClientGamePacketListener> clientbound() {
        if (clientbound == null) {
            clientbound = GameProtocols.CLIENTBOUND_TEMPLATE.bind(RegistryFriendlyByteBuf.decorator(MinecraftServer.getServer().registryAccess()));
        }
        return clientbound;
    }

    private static ProtocolInfo<ServerGamePacketListener> serverbound() {
        if (serverbound == null) {
            serverbound = GameProtocols.SERVERBOUND_TEMPLATE.bind(RegistryFriendlyByteBuf.decorator(MinecraftServer.getServer().registryAccess()), new GameProtocols.Context() { // context: allow creative-slot and command block packets from any sender
                @Override public boolean hasInfiniteMaterials() { return true; }
                @Override public boolean canUseCommandBlocks() { return true; } // MultiPaper - 26.3 added this to Context
            });
        }
        return serverbound;
    }

    public static Packet<? super ClientGamePacketListener> readClientbound(ByteBuf buf) {
        return clientbound().codec().decode(buf);
    }

    public static Packet<? super ServerGamePacketListener> readServerbound(ByteBuf buf) {
        return serverbound().codec().decode(buf);
    }

    @SuppressWarnings("unchecked")
    public static void writeClientbound(ByteBuf buf, Packet<?> packet) {
        clientbound().codec().encode(buf, (Packet<? super ClientGamePacketListener>) packet);
    }

    @SuppressWarnings("unchecked")
    public static void writeServerbound(ByteBuf buf, Packet<?> packet) {
        serverbound().codec().encode(buf, (Packet<? super ServerGamePacketListener>) packet);
    }
}
