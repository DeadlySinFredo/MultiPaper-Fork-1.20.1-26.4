package puregero.multipaper.externalserverprotocol;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import puregero.multipaper.ExternalServerConnection;
import puregero.multipaper.MultiPaper;

import java.util.UUID;

public class PlayerListNameUpdatePacket extends ExternalServerPacket {

    private final UUID uuid;
    private final Component listName;

    public PlayerListNameUpdatePacket(ServerPlayer player) {
        this.uuid = player.getUUID();
        this.listName = player.listName;
    }

    public PlayerListNameUpdatePacket(FriendlyByteBuf in) {
        uuid = in.readUUID();
        listName = in.readBoolean() ? net.minecraft.network.chat.ComponentSerialization.CODEC.parse(MinecraftServer.getServer().registryAccess().createSerializationContext(com.mojang.serialization.JsonOps.INSTANCE), com.google.gson.JsonParser.parseString(in.readUtf())).getOrThrow(com.google.gson.JsonParseException::new) : null; // null: default name
    }

    @Override
    public void write(FriendlyByteBuf out) {
        out.writeUUID(uuid);
        out.writeBoolean(listName != null);
        if (listName != null) out.writeUtf(net.minecraft.network.chat.ComponentSerialization.CODEC.encodeStart(MinecraftServer.getServer().registryAccess().createSerializationContext(com.mojang.serialization.JsonOps.INSTANCE), listName).getOrThrow(com.google.gson.JsonParseException::new).toString());
    }

    @Override
    public void handle(ExternalServerConnection connection) {
        MultiPaper.runSync(() -> {
            ServerPlayer player = MinecraftServer.getServer().getPlayerList().getPlayer(uuid);

            if (player != null) {
                player.listName = listName;

                for (ServerPlayer receiver : MinecraftServer.getServer().getPlayerList().players) {
                    if (MultiPaper.isRealPlayer(receiver) && receiver.getBukkitEntity().canSee(player.getBukkitEntity())) {
                        receiver.connection.send(new ClientboundPlayerInfoUpdatePacket(ClientboundPlayerInfoUpdatePacket.Action.UPDATE_DISPLAY_NAME, player));
                    }
                }
            }
        });
    }
}
