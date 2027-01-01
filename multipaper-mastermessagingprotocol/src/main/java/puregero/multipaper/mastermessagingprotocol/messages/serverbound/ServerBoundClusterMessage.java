package puregero.multipaper.mastermessagingprotocol.messages.serverbound;

import puregero.multipaper.mastermessagingprotocol.ExtendedByteBuf;

/** Login with a password, state of the masters and replication between them; see {@link puregero.multipaper.mastermessagingprotocol.ClusterProtocol}. */
public class ServerBoundClusterMessage extends ServerBoundMessage {

    public final byte[] payload;

    public ServerBoundClusterMessage(byte[] payload) {
        this.payload = payload;
    }

    public ServerBoundClusterMessage(ExtendedByteBuf byteBuf) {
        payload = new byte[byteBuf.readableBytes()];
        byteBuf.readBytes(payload);
    }

    @Override
    public void write(ExtendedByteBuf byteBuf) {
        byteBuf.writeBytes(payload);
    }

    @Override
    public void handle(ServerBoundMessageHandler handler) {
        // Taken by onMessage() of the handlers that know it
    }
}
