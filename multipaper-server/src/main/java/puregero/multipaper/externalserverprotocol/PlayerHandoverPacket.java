package puregero.multipaper.externalserverprotocol;

import net.minecraft.network.FriendlyByteBuf;
import puregero.multipaper.ExternalServerConnection;
import puregero.multipaper.MultiPaper;
import puregero.multipaper.PlayerHandover;

import java.util.UUID;

/** Asks the server a player is on to hand him over, and says that this is done. */
public class PlayerHandoverPacket extends ExternalServerPacket {

    private final UUID uuid;
    private final boolean done;

    public PlayerHandoverPacket(UUID uuid, boolean done) {
        this.uuid = uuid;
        this.done = done;
    }

    public PlayerHandoverPacket(FriendlyByteBuf in) {
        uuid = in.readUUID();
        done = in.readBoolean();
    }

    @Override
    public void write(FriendlyByteBuf out) {
        out.writeUUID(uuid);
        out.writeBoolean(done);
    }

    @Override
    public void handle(ExternalServerConnection connection) {
        MultiPaper.runSync(() -> {
            if (done) {
                PlayerHandover.done(uuid);
            } else {
                PlayerHandover.release(uuid, connection);
            }
        });
    }
}
