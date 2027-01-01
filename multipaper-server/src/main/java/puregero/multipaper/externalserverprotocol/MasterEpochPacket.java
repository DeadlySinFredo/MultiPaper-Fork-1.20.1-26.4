package puregero.multipaper.externalserverprotocol;

import net.minecraft.network.FriendlyByteBuf;
import puregero.multipaper.ExternalServerConnection;
import puregero.multipaper.MultiPaper;

/** Another master has taken over: nobody may stay with the old one, even if it can still be reached from here. */
public class MasterEpochPacket extends ExternalServerPacket {

    private final long epoch;

    public MasterEpochPacket(long epoch) {
        this.epoch = epoch;
    }

    public MasterEpochPacket(FriendlyByteBuf in) {
        epoch = in.readLong();
    }

    @Override
    public void write(FriendlyByteBuf out) {
        out.writeLong(epoch);
    }

    @Override
    public void handle(ExternalServerConnection connection) {
        MultiPaper.getConnection().onNewerMaster(epoch);
    }
}
