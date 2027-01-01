package puregero.multipaper.mastermessagingprotocol.messages.masterbound;

import puregero.multipaper.mastermessagingprotocol.ExtendedByteBuf;

/** Login with a password, state of the masters and replication between them; see {@link puregero.multipaper.mastermessagingprotocol.ClusterProtocol}. */
public class MasterBoundClusterMessage extends MasterBoundMessage {

    public final byte[] payload;

    public MasterBoundClusterMessage(byte[] payload) {
        this.payload = payload;
    }

    public MasterBoundClusterMessage(ExtendedByteBuf byteBuf) {
        payload = new byte[byteBuf.readableBytes()];
        byteBuf.readBytes(payload);
    }

    @Override
    public void write(ExtendedByteBuf byteBuf) {
        byteBuf.writeBytes(payload);
    }

    @Override
    public void handle(MasterBoundMessageHandler handler) {
        // Taken by onMessage() of the handlers that know it
    }
}
