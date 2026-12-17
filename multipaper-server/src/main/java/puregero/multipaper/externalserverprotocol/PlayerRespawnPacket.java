package puregero.multipaper.externalserverprotocol;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.event.player.PlayerRespawnEvent;
import puregero.multipaper.ExternalServerConnection;
import puregero.multipaper.MultiPaper;

import javax.annotation.Nullable;
import java.util.UUID;

/** Respawns a player on the server that owns it (1.21: the owner works out the respawn position itself). */
public class PlayerRespawnPacket extends ExternalServerPacket {

    private final UUID uuid;
    private final boolean alive;
    private final Entity.RemovalReason removalReason;
    private final PlayerRespawnEvent.RespawnReason reason;
    private final @Nullable String world;
    private final double x;
    private final double y;
    private final double z;
    private final float yaw;
    private final float pitch;

    public PlayerRespawnPacket(ServerPlayer player, boolean alive, Entity.RemovalReason removalReason, PlayerRespawnEvent.RespawnReason reason, @Nullable Location location) {
        this.uuid = player.getUUID();
        this.alive = alive;
        this.removalReason = removalReason;
        this.reason = reason;
        ServerLevel level = location == null || location.getWorld() == null ? null : ((CraftWorld) location.getWorld()).getHandle();
        this.world = level == null ? null : level.levelStorageAccess.getLevelId();
        this.x = location == null ? 0 : location.getX();
        this.y = location == null ? 0 : location.getY();
        this.z = location == null ? 0 : location.getZ();
        this.yaw = location == null ? 0 : location.getYaw();
        this.pitch = location == null ? 0 : location.getPitch();
    }

    public PlayerRespawnPacket(FriendlyByteBuf in) {
        uuid = in.readUUID();
        alive = in.readBoolean();
        removalReason = Entity.RemovalReason.valueOf(in.readUtf());
        reason = PlayerRespawnEvent.RespawnReason.valueOf(in.readUtf());
        world = in.readBoolean() ? in.readUtf() : null;
        x = in.readDouble();
        y = in.readDouble();
        z = in.readDouble();
        yaw = in.readFloat();
        pitch = in.readFloat();
    }

    @Override
    public void write(FriendlyByteBuf out) {
        out.writeUUID(uuid);
        out.writeBoolean(alive);
        out.writeUtf(removalReason.name());
        out.writeUtf(reason.name());
        out.writeBoolean(world != null);
        if (world != null) out.writeUtf(world);
        out.writeDouble(x);
        out.writeDouble(y);
        out.writeDouble(z);
        out.writeFloat(yaw);
        out.writeFloat(pitch);
    }

    @Override
    public void handle(ExternalServerConnection connection) {
        MultiPaper.runSync(() -> {
            ServerPlayer player = MinecraftServer.getServer().getPlayerList().getPlayer(uuid);
            if (player == null) return;
            Location location = world == null ? null : new Location(Bukkit.getWorld(world), x, y, z, yaw, pitch);
            MinecraftServer.getServer().getPlayerList().respawn(player, alive, removalReason, reason, location);
        });
    }
}
