package puregero.multipaper.commands;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.LecternMenu;
import net.minecraft.world.inventory.SimpleContainerData;
import org.bukkit.Material;
import org.bukkit.command.CommandSender;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.craftbukkit.inventory.CraftItemStack;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BookMeta;
import org.spigotmc.TicksPerSecondCommand;
import puregero.multipaper.ExternalServer;
import puregero.multipaper.MultiPaper;
import puregero.multipaper.externalserverprotocol.ServerStatsPacket;

import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * {@code /tps}: a book with one page for every server of the network. It is shown as a lectern, because only then the
 * server is told when a page is turned and can fill in fresh values. The console, and everybody with an argument
 * ({@code /tps mem}, {@code /tps text}), gets the text of the original command.
 */
public class TpsCommand extends TicksPerSecondCommand {

    public TpsCommand(String name) {
        super(name);
    }

    @Override
    public boolean execute(CommandSender sender, String label, String[] args) {
        if (args.length > 0 || !(sender instanceof CraftPlayer player)) {
            return super.execute(sender, label, args);
        }
        if (testPermission(sender)) {
            ServerPlayer handle = player.getHandle();
            handle.openMenu(new SimpleMenuProvider((id, inventory, opener) -> new Menu(id, inventory, new SimpleContainer(1), player), net.minecraft.network.chat.Component.literal("TPS")));
        }
        return true;
    }

    private static final class Menu extends LecternMenu {

        private final SimpleContainer book;
        private final Player reader;

        private Menu(int id, Inventory inventory, SimpleContainer book, Player reader) {
            super(id, book, new SimpleContainerData(1), inventory);
            this.book = book;
            this.reader = reader;
            refresh();
        }

        private int refresh() {
            List<ExternalServer> servers = servers();
            book.setItem(0, CraftItemStack.asNMSCopy(book(servers, reader.locale().getLanguage().equals("de"))));
            return servers.size();
        }

        @Override
        public void clicked(int slot, int button, net.minecraft.world.inventory.ContainerInput type, net.minecraft.world.entity.player.Player player) {
            // The vanilla client has no slots to click here, a modified one must not get the book
        }

        @Override
        public boolean clickMenuButton(net.minecraft.world.entity.player.Player player, int button) {
            int page = switch (button) {
                case 1 -> getPage() - 1;
                case 2 -> getPage() + 1;
                default -> button - 100; // jump to a page; 3 would be to take the book
            };
            if (page < 0) {
                return false;
            }
            setData(0, Math.min(page, refresh() - 1));
            return true;
        }
    }

    private static List<ExternalServer> servers() {
        return MultiPaper.getConnection().getServersMap().values().stream().sorted(Comparator.comparing(ExternalServer::getName)).toList();
    }

    private static ItemStack book(List<ExternalServer> servers, boolean german) {
        ItemStack item = new ItemStack(Material.WRITTEN_BOOK);
        BookMeta meta = (BookMeta) item.getItemMeta();
        meta.setTitle("TPS");
        meta.setAuthor("MultiPaper");
        for (ExternalServer server : servers) {
            meta.addPages(page(server, german));
        }
        item.setItemMeta(meta);
        return item;
    }

    private static Component page(ExternalServer server, boolean german) {
        TextComponent.Builder page = Component.text().append(Component.text(server.getName(), NamedTextColor.DARK_BLUE, TextDecoration.BOLD));
        if (server.isMe()) {
            page.append(Component.text(german ? " (hier)" : " (here)", NamedTextColor.DARK_GRAY));
        }
        ServerStatsPacket stats = ServerStatsPacket.of(server);
        if (stats == null || !(server.isMe() || server.isAlive())) {
            return page.append(Component.text(german ? "\n\nkeine Antwort" : "\n\nnot responding", NamedTextColor.DARK_RED)).build();
        }

        int averages = stats.tps.length;
        page.append(Component.text("\n\nTPS", NamedTextColor.BLACK, TextDecoration.BOLD));
        for (int i = 0; i < 3 && averages >= 3; i++) {
            double tps = stats.tps[averages - 3 + i];
            page.append(Component.text("\n " + new String[] {"1 min: ", "5 min: ", "15 min: "}[i], NamedTextColor.BLACK))
                    .append(Component.text(number(Math.min(tps, 20)), tps > 18 ? NamedTextColor.DARK_GREEN : tps > 16 ? NamedTextColor.GOLD : NamedTextColor.RED));
        }
        page.append(Component.text("\nMSPT: ", NamedTextColor.BLACK))
                .append(Component.text(number(stats.mspt), stats.mspt < 40 ? NamedTextColor.DARK_GREEN : stats.mspt < 50 ? NamedTextColor.GOLD : NamedTextColor.RED));
        long minutes = stats.uptimeSeconds / 60;
        return page.append(Component.text("\n\n" + (german ? "Spieler: " : "Players: ") + stats.players
                + "\nRAM: " + number(stats.usedMemory / 1024.0) + "/" + number(stats.maxMemory / 1024.0) + " GB"
                + "\nChunks: " + stats.chunks
                + (german ? "\nEntitys: " : "\nEntities: ") + stats.entities
                + (german ? "\nLaufzeit: " : "\nUptime: ") + minutes / 60 + "h " + minutes % 60 + "m", NamedTextColor.BLACK)).build();
    }

    private static String number(double value) {
        return String.format(Locale.ROOT, "%.1f", value);
    }
}
