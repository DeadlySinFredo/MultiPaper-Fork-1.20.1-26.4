package puregero.multipaper.server.handlers;

import puregero.multipaper.mastermessagingprotocol.messages.masterbound.WriteTickTimeMessage;
import puregero.multipaper.mastermessagingprotocol.messages.serverbound.ServerInfoUpdateMessage;
import puregero.multipaper.server.ServerConnection;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public class WriteTickTimeHandler {
    private static final Map<String, Long> lastUpdates = new ConcurrentHashMap<>();

    public static void handle(ServerConnection connection, WriteTickTimeMessage message) {
        connection.getTimer().append(message.tickTime);
        boolean stopping = connection.getTps() > 0 && message.tps == 0;
        connection.setTps(message.tps);
        
        if (message.tickTime == -1) {
            connection.setTps(-1);
        }

        if (lastUpdates.getOrDefault(connection.getBungeeCordName(), 0L) < System.currentTimeMillis() - 1000 || connection.getTps() == -1 || stopping) {
            lastUpdates.put(connection.getBungeeCordName(), System.currentTimeMillis());

            ServerConnection.broadcastAll(new ServerInfoUpdateMessage(connection.getBungeeCordName(), (int) connection.getTimer().averageInMillis(), (float) connection.getTps()));
        }
    }
}
