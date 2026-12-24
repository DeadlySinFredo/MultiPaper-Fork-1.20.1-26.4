package puregero.multipaper.commands;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.tree.LiteralCommandNode;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.commands.arguments.MessageArgument;
import net.minecraft.network.chat.ChatType;
import net.minecraft.network.chat.OutgoingChatMessage;
import net.minecraft.network.chat.PlayerChatMessage;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.PlayerList;
import puregero.multipaper.MultiPaper;
import puregero.multipaper.externalserverprotocol.ReplyTargetPacket;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

/**
 * {@code /r} and {@code /reply}: answers whoever the player last exchanged a private message with, on whatever server
 * that player is. {@code /msg} already finds the players of the other servers; it is registered again here, over the
 * vanilla one, only to remember who talked to whom.
 */
public class MessageCommands {

    private static final Cache<UUID, UUID> LAST_PARTNER = CacheBuilder.newBuilder().maximumSize(10_000).build();

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        // Same names as the vanilla nodes: brigadier merges them and takes the new action, /tell and /w lead here too
        dispatcher.register(Commands.literal("msg")
                .then(Commands.argument("targets", EntityArgument.players())
                        .then(Commands.argument("message", MessageArgument.message()).executes(context -> {
                            Collection<ServerPlayer> targets = EntityArgument.getPlayers(context, "targets");
                            if (!targets.isEmpty()) {
                                MessageArgument.resolveChatMessage(context, "message", message -> send(context.getSource(), targets, message));
                            }
                            return targets.size();
                        }))));

        LiteralCommandNode<CommandSourceStack> reply = dispatcher.register(Commands.literal("reply")
                .then(Commands.argument("message", MessageArgument.message()).executes(context -> {
                    ServerPlayer target = partner(context.getSource());
                    MessageArgument.resolveChatMessage(context, "message", message -> send(context.getSource(), List.of(target), message));
                    return 1;
                })));
        dispatcher.register(Commands.literal("r").redirect(reply));
    }

    private static ServerPlayer partner(CommandSourceStack source) throws CommandSyntaxException {
        ServerPlayer sender = source.getPlayerOrException();
        UUID partner = LAST_PARTNER.getIfPresent(sender.getUUID());
        ServerPlayer target = partner == null ? null : source.getServer().getPlayerList().getPlayer(partner);
        if (target == null || !sender.getBukkitEntity().canSee(target.getBukkitEntity())) {
            throw EntityArgument.NO_PLAYERS_FOUND.create();
        }
        return target;
    }

    /** As the vanilla /msg. */
    private static void send(CommandSourceStack source, Collection<ServerPlayer> targets, PlayerChatMessage message) {
        ChatType.Bound incoming = ChatType.bind(ChatType.MSG_COMMAND_INCOMING, source);
        OutgoingChatMessage tracked = OutgoingChatMessage.create(message);
        boolean fullyFiltered = false;

        for (ServerPlayer target : targets) {
            ChatType.Bound outgoing = ChatType.bind(ChatType.MSG_COMMAND_OUTGOING, source).withTargetName(target.getDisplayName());
            source.sendChatMessage(tracked, false, outgoing);
            boolean filtered = source.shouldFilterMessageTo(target);
            target.sendChatMessage(tracked, filtered, incoming);
            fullyFiltered |= filtered && message.isFullyFiltered();

            ServerPlayer sender = source.getPlayer();
            if (sender != null) {
                remember(sender.getUUID(), target.getUUID());
                MultiPaper.broadcastPacketToExternalServers(new ReplyTargetPacket(sender.getUUID(), target.getUUID()));
            }
        }

        if (fullyFiltered) {
            source.sendSystemMessage(PlayerList.CHAT_FILTERED_FULL);
        }
    }

    public static void remember(UUID sender, UUID target) {
        LAST_PARTNER.put(sender, target);
        LAST_PARTNER.put(target, sender);
    }
}
