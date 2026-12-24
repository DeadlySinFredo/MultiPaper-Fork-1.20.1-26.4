package multipapercloud.testclient;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import org.geysermc.mcprotocollib.network.Session;
import org.geysermc.mcprotocollib.network.event.session.DisconnectedEvent;
import org.geysermc.mcprotocollib.network.event.session.SessionAdapter;
import org.geysermc.mcprotocollib.network.packet.Packet;
import org.geysermc.mcprotocollib.protocol.MinecraftProtocol;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.ClientboundLoginPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.ClientboundPlayerInfoUpdatePacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.ClientboundSystemChatPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.ServerboundChatCommandPacket;
import org.geysermc.mcprotocollib.protocol.packet.login.clientbound.ClientboundCustomQueryPacket;
import org.geysermc.mcprotocollib.protocol.packet.login.serverbound.ServerboundCustomQueryAnswerPacket;

/**
 * The headless Minecraft client of test-m4.sh, in offline mode: joins HOST:PORT as NAME and prints one line per
 * event on standard output: {@code LOGIN n} for the n-th join of a world (the first server, then each server the
 * proxy moves it to), {@code CHAT json} for a system message, {@code PLAYERINFO name} for a player added to the
 * tab list, {@code ENTITY TYPE uuid} for a spawned entity (players with their name), {@code DISCONNECTED json} at the end. Each line read
 * from standard input is sent as a command (without its leading slash); the end of the input ends the client.
 *
 * <p>Usage: java -cp 'lib/*' multipapercloud.testclient.Main HOST PORT NAME
 */
public final class Main {

    public static void main(String[] args) throws Exception {
        if (args.length != 3) {
            System.err.println("usage: Main HOST PORT NAME");
            System.exit(2);
        }
        Session session = createSession(args[0], Integer.parseInt(args[1]), new MinecraftProtocol(args[2]));
        java.util.Map<java.util.UUID, String> names = new java.util.concurrent.ConcurrentHashMap<>();
        AtomicInteger logins = new AtomicInteger();
        CountDownLatch ended = new CountDownLatch(1);
        Actions actions = new Actions(session, Session.class, Packet.class, MinecraftProtocol.class);
        session.addListener(new SessionAdapter() {
            @Override
            public void packetReceived(Session from, Packet packet) {
                try {
                    String line = actions.received(packet);
                    if (line != null) {
                        say(line);
                    }
                } catch (Exception e) {
                    say("ACTION " + packet.getClass().getSimpleName() + " " + e);
                }
                if (packet instanceof ClientboundLoginPacket) {
                    say("LOGIN " + logins.incrementAndGet());
                } else if (packet instanceof ClientboundCustomQueryPacket query) {
                    // As the vanilla client does: "not understood". Paper behind Velocity asks this way for the
                    // forwarded player data and, without an answer, would wait instead of turning the client away.
                    from.send(new ServerboundCustomQueryAnswerPacket(query.getMessageId()));
                } else if (packet instanceof ClientboundPlayerInfoUpdatePacket info) {
                    for (var entry : info.getEntries()) {
                        if (entry.getProfile() != null) {
                            names.put(entry.getProfileId(), entry.getProfile().getName());
                            say("PLAYERINFO " + entry.getProfile().getName());
                        }
                    }
                } else if (packet.getClass().getSimpleName().equals("ClientboundAddEntityPacket")) {
                    // by name: the class moved packages between MCProtocolLib releases
                    try {
                        Object type = packet.getClass().getMethod("getType").invoke(packet);
                        java.util.UUID uuid = (java.util.UUID) packet.getClass().getMethod("getUuid").invoke(packet);
                        say("ENTITY " + type + " " + names.getOrDefault(uuid, uuid.toString()) + " " + packet.getClass().getMethod("getEntityId").invoke(packet));
                    } catch (ReflectiveOperationException e) {
                        throw new IllegalStateException(e);
                    }
                } else if (packet instanceof ClientboundSystemChatPacket chat) {
                    say("CHAT " + json(chat.getContent()));
                }
            }

            @Override
            public void disconnected(DisconnectedEvent event) {
                say("DISCONNECTED " + json(event.getReason())
                        + (event.getCause() == null ? "" : " cause=" + event.getCause()));
                ended.countDown();
            }
        });
        session.getClass().getMethod("connect", boolean.class).invoke(session, true);

        Thread input = Thread.ofPlatform().daemon().start(() -> {
            try (BufferedReader in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
                for (String line; (line = in.readLine()) != null; ) {
                    if (line.startsWith("!")) {
                        try {
                            actions.command(line.strip());
                            say("DID " + line.strip());
                        } catch (Exception e) {
                            say("ACTION " + line.strip() + " " + e + (e.getCause() == null ? "" : " " + e.getCause()));
                        }
                    } else if (!line.isBlank()) {
                        session.send(new ServerboundChatCommandPacket(line.strip().replaceFirst("^/", "")));
                        say("SENT " + line.strip());
                    }
                }
            } catch (Exception e) {
                say("INPUT " + e);
            }
            session.disconnect("end of input");
        });
        ended.await();
        input.interrupt();
        System.exit(0);
    }

    /** The session API changed in MCProtocolLib 26.x: a factory there, TcpClientSession before. */
    private static Session createSession(String host, int port, MinecraftProtocol protocol) throws Exception {
        try {
            Object factory = Class.forName("org.geysermc.mcprotocollib.network.factory.ClientNetworkSessionFactory")
                    .getMethod("factory").invoke(null);
            factory = factory.getClass().getMethod("setAddress", String.class, int.class).invoke(factory, host, port);
            // setProtocol takes a PacketProtocol in 26.x and a MinecraftProtocol in 1.21.4
            for (java.lang.reflect.Method method : factory.getClass().getMethods()) {
                if (method.getName().equals("setProtocol") && method.getParameterCount() == 1 && method.getParameterTypes()[0].isInstance(protocol)) {
                    factory = method.invoke(factory, protocol);
                    break;
                }
            }
            return (Session) factory.getClass().getMethod("create").invoke(factory);
        } catch (ClassNotFoundException old) {
            return (Session) Class.forName("org.geysermc.mcprotocollib.network.tcp.TcpClientSession")
                    .getConstructor(String.class, int.class, Class.forName("org.geysermc.mcprotocollib.network.packet.PacketProtocol"))
                    .newInstance(host, port, protocol);
        }
    }

    private static String json(Component component) {
        return component == null ? "null" : GsonComponentSerializer.gson().serialize(component);
    }

    private static synchronized void say(String line) {
        System.out.println(line);
        System.out.flush();
    }
}
