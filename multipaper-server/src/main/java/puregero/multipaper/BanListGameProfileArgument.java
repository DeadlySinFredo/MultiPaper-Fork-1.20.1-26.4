package puregero.multipaper;

import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import net.minecraft.commands.ParseContext;
import net.minecraft.commands.arguments.GameProfileArgument;
import net.minecraft.commands.arguments.SerializableArgument;
import net.minecraft.commands.suggestions.SuggestionContext;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.players.UserBanListEntry;

import java.util.Collection;
import java.util.Collections;
import java.util.concurrent.CompletableFuture;

// 26.4: GameProfileArgument can no longer be extended, so this wraps it and reports its type (clients see a game profile argument)
public class BanListGameProfileArgument implements SerializableArgument<GameProfileArgument.Result> {
    @Override
    public GameProfileArgument.Result parse(StringReader stringReader, ParseContext context) throws CommandSyntaxException {
        int cursor = stringReader.getCursor();

        while(stringReader.canRead() && stringReader.peek() != ' ') {
            stringReader.skip();
        }

        String username = stringReader.getString().substring(cursor, stringReader.getCursor());

        for (UserBanListEntry entry : MinecraftServer.getServer().getPlayerList().getBans().getEntries()) {
            if (entry.getUser() != null && entry.getUser().name() != null && entry.getUser().name().equalsIgnoreCase(username)) {
                return (source) -> Collections.singleton(entry.getUser());
            }
        }

        stringReader.setCursor(cursor);

        return GameProfileArgument.INSTANCE.parse(stringReader, context);
    }

    @Override
    public CompletableFuture<Suggestions> listSuggestions(CommandContext<? extends SuggestionContext> context, SuggestionsBuilder builder) throws CommandSyntaxException {
        return GameProfileArgument.INSTANCE.listSuggestions(context, builder);
    }

    @Override
    public SerializableArgument.Type<GameProfileArgument> type() {
        return GameProfileArgument.TYPE;
    }

    @Override
    public Collection<String> getExamples() {
        return GameProfileArgument.INSTANCE.getExamples();
    }
}
