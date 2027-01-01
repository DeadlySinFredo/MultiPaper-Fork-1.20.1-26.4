package puregero.multipaper.server.cluster;

import puregero.multipaper.mastermessagingprotocol.MessageBootstrap;
import puregero.multipaper.mastermessagingprotocol.secure.NoiseHandshake;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Properties;

/** master.properties next to the worlds. */
public final class MasterConfig {

    private static final Path FILE = Path.of("master.properties");
    private static final String TEMPLATE = """
            # Password that servers and other masters need to connect. The same one goes into multipaper.yml of every
            # server (master-connection.password). With a password all connections between servers and masters are encrypted.
            # Empty: anybody who reaches the port can connect and read along. Use a long random one, for example
            # %s
            password=

            # Other masters, separated by commas, for example 192.168.0.11:35353. One master is active, the others keep a
            # copy of everything and one of them takes over when it fails. List all masters in multipaper.yml of every
            # server too (master-connection.master-address, separated by commas).
            # With two masters a network split between them can only be resolved with the servers' help; three masters
            # decide by majority.
            peers=

            # Seconds without an answer until a master counts as failed.
            timeout-seconds=5
            """;

    public static String password = "";
    public static List<String> peers = List.of();
    public static long timeoutMillis = 5000;

    private MasterConfig() {
    }

    private static String suggestion() {
        byte[] random = new byte[24];
        new java.security.SecureRandom().nextBytes(random);
        return java.util.Base64.getUrlEncoder().encodeToString(random);
    }

    public static void load() {
        Properties properties = new Properties();
        try {
            if (!Files.exists(FILE)) {
                Files.writeString(FILE, TEMPLATE.formatted(suggestion()));
                try {
                    Files.setPosixFilePermissions(FILE, java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
                } catch (UnsupportedOperationException windows) {
                    // no such permissions there
                }
            }
            try (Reader reader = Files.newBufferedReader(FILE)) {
                properties.load(reader);
            }
        } catch (IOException e) {
            // Without its settings the master might run without a password
            throw new IllegalStateException("Cannot read " + FILE.toAbsolutePath(), e);
        }
        password = properties.getProperty("password", "").strip();
        peers = Arrays.stream(properties.getProperty("peers", "").split(",")).map(String::strip).filter(peer -> !peer.isEmpty()).toList();
        timeoutMillis = Math.max(2, Long.parseLong(properties.getProperty("timeout-seconds", "5").strip())) * 1000;
        if (password.isEmpty()) {
            System.out.println("[MultiPaperMaster] No password is set in master.properties: connections are not encrypted, keep this port in a private network");
        } else {
            MessageBootstrap.key = NoiseHandshake.key(password);
        }
    }
}
