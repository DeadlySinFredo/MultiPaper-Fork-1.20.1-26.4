package puregero.multipaper.externalserverprotocol;

import net.minecraft.network.FriendlyByteBuf;
import puregero.multipaper.ExternalServerConnection;
import puregero.multipaper.commands.MessageCommands;

import java.util.UUID;

/** Who sent a private message to whom, so that both can answer with /r on every server. */
public class ReplyTargetPacket extends ExternalServerPacket {

    private final UUID sender;
    private final UUID target;

    public ReplyTargetPacket(UUID sender, UUID target) {
        this.sender = sender;
        this.target = target;
    }

    public ReplyTargetPacket(FriendlyByteBuf in) {
        sender = in.readUUID();
        target = in.readUUID();
    }

    @Override
    public void write(FriendlyByteBuf out) {
        out.writeUUID(sender);
        out.writeUUID(target);
    }

    @Override
    public void handle(ExternalServerConnection connection) {
        MessageCommands.remember(sender, target);
    }
}
