package puregero.multipaper.server.cluster;

import puregero.multipaper.mastermessagingprotocol.ClusterProtocol;
import puregero.multipaper.mastermessagingprotocol.ClusterProtocol.State;
import puregero.multipaper.mastermessagingprotocol.MessageBootstrap;
import puregero.multipaper.mastermessagingprotocol.messages.serverbound.ServerBoundClusterMessage;
import puregero.multipaper.server.ServerConnection;
import puregero.multipaper.server.handlers.CallDataStorageHandler;
import puregero.multipaper.server.handlers.RequestEntityIdBlockHandler;

import java.io.DataInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * Decides which master is the active one. Only the active master serves the game servers; the others copy it.
 * <p>
 * The epoch (see {@link ClusterProtocol#term}) says how new a copy is. A master is only elected with the votes of most
 * masters, and nobody votes for one whose files are older than the newest epoch the voter has heard of. When the active
 * master goes on without one of its copies it raises the epoch and confirms nothing more until most masters know that, so
 * a copy that missed something can never be elected.
 * <p>
 * Two masters have no majority. There the servers decide: they remember the newest epoch, and a standby that cannot reach
 * the other master only takes over when a server that has lost its active master asks for it.
 */
public final class MasterCluster {

    private static final Path STATE_FILE = Path.of("master-state.properties");
    private static final long GRACE_MILLIS = 2000;
    /** The slowest server needs this long to notice a silent master and to find the new one. */
    private static final long SETTLE_MILLIS = 6000;

    private static final String id = UUID.randomUUID().toString();
    private static volatile long epoch;
    private static volatile long known;
    private static volatile long term;
    private static volatile boolean active = true;
    private static volatile boolean synced = true;
    private static volatile PeerConnection leader;
    private static volatile List<PeerConnection> peers = List.of();
    private static volatile long settledAt;
    private static boolean wasActive;
    private static boolean hasData;
    private static boolean sawLeader;
    private static boolean forced;
    private static boolean stopping;
    private static boolean alone;
    private static long withoutLeaderSince;
    private static long lonelySince;
    private static long demotedAt;
    private static long candidateTerm;
    private static long candidateSince;
    private static final Set<PeerConnection> votes = new HashSet<>();
    private static long lastServerLogin;
    private static long serversEpoch;
    private static String lastHint = "";

    private MasterCluster() {
    }

    /** Without other masters this one is simply active, as it always was. */
    public static synchronized void start() {
        if (MasterConfig.peers.isEmpty()) {
            if (Files.exists(STATE_FILE)) {
                // It was one of several masters: the servers have to accept it as the newest one
                load();
                if (!synced) {
                    System.out.println("[MultiPaperMaster] Warning: this master runs alone now, but its copy of the other master was not complete");
                }
                term = nextTerm();
                epoch = known = ClusterProtocol.firstEpoch(term);
                synced = true;
                wasActive = true;
                save();
            }
            return;
        }
        active = false;
        load();
        hasData = Replication.hasWorld();
        peers = MasterConfig.peers.stream().map(PeerConnection::new).toList();
        System.out.println("[MultiPaperMaster] " + (peers.size() + 1) + " masters, looking for the active one...");
        MessageBootstrap.getEventLoopGroup().next().scheduleWithFixedDelay(() -> {
            try {
                tick();
            } catch (Throwable e) {
                e.printStackTrace();
            }
        }, 0, 500, TimeUnit.MILLISECONDS);
    }

    public static boolean hasPeers() {
        return !peers.isEmpty();
    }

    public static boolean isActive() {
        return active;
    }

    /** Right after a takeover the servers first have to tell which chunks they have before anybody may read one. */
    public static boolean isSettled() {
        return settledAt == 0 || System.currentTimeMillis() >= settledAt;
    }

    static State state() {
        return new State(id, epoch, known, term, active, synced, hasData, active || leader != null);
    }

    private static int total() {
        return peers.size() + 1;
    }

    private static boolean isMajority(int masters) {
        return masters * 2 > total();
    }

    private static long nextTerm() {
        return 1 + peers.stream().map(PeerConnection::state).filter(Objects::nonNull)
                .mapToLong(state -> Math.max(state.term(), ClusterProtocol.term(Math.max(state.epoch(), state.known()))))
                .reduce(Math.max(term, ClusterProtocol.term(known)), Math::max);
    }

    private static synchronized void tick() {
        if (stopping) {
            return;
        }
        long now = System.currentTimeMillis();
        peers.forEach(PeerConnection::tick);
        if (peers.stream().anyMatch(PeerConnection::isMyself)) {
            peers = peers.stream().filter(peer -> !peer.isMyself()).toList();
        }
        List<PeerConnection> reachable = peers.stream().filter(PeerConnection::isReachable).toList();
        boolean majority = total() < 3 || isMajority(reachable.size() + 1);
        PeerConnection other = reachable.stream().filter(peer -> peer.state().active()).max(Comparator.comparingLong(peer -> peer.state().epoch())).orElse(null);

        if (active) {
            alone &= !majority;
            lonelySince = majority || alone ? 0 : lonelySince == 0 ? now : lonelySince;
            if (other != null && (other.state().epoch() > epoch || other.state().epoch() == epoch && other.state().id().compareTo(id) < 0)) {
                demote("master " + other + " took over");
            } else if (reachable.stream().anyMatch(peer -> peer.state().term() > ClusterProtocol.term(epoch))) {
                demote("another master has been voted for");
            } else if (lonelySince != 0 && now - lonelySince > GRACE_MILLIS / 2) { // before the others elect a new one
                demote("most of the other masters cannot be reached");
            }
            return;
        }

        if (other != null) {
            sawLeader = true;
            forced = false;
            withoutLeaderSince = 0;
            if (ClusterProtocol.term(other.state().epoch()) < term || other.state().epoch() < known) {
                return; // it does not know yet that its time is over
            }
            if (leader != other || !other.isFollowed()) {
                follow(other, now);
            }
            return;
        }

        if (leader != null) {
            leader.unfollow();
            leader = null;
        }
        if (withoutLeaderSince == 0) {
            withoutLeaderSince = now;
        }
        if (!forced && now - withoutLeaderSince < (sawLeader ? GRACE_MILLIS : MasterConfig.timeoutMillis) || !isIdle(now)) {
            return;
        }
        if (forced) {
            promote(nextTerm(), true);
        } else if (!majority) {
            hint("Waiting for more masters: only " + (reachable.size() + 1) + " of " + total() + " can be reached. Type 'activate' if the others are really off");
        } else if (reachable.stream().anyMatch(peer -> peer.state().seesActive())) {
            hint("Another master still has a connection to the active one, waiting");
        } else if (epoch == 0 && hasData && reachable.stream().anyMatch(peer -> peer.state().hasData() && peer.state().epoch() == 0)) {
            hint("More than one master has a world. Type 'activate' at the one whose world should be used, the others will copy it");
        } else if (!eligible(state()) || reachable.stream().anyMatch(peer -> peer.state().known() > epoch)) {
            hint("This master has no complete copy of the newest files and waits for one that has. Type 'activate' to use its files anyway");
        } else if (total() == 2 && reachable.isEmpty()) {
            // The other one may be alive behind a broken network or have newer files. The servers know that
            if (lastServerLogin <= withoutLeaderSince) {
                hint("The other master cannot be reached, and no server has lost it. Type 'activate' if the other one is really off");
            } else if (serversEpoch > epoch) {
                hint("The other master cannot be reached, but has newer files than this one (" + ClusterProtocol.describe(serversEpoch) + ", here " + ClusterProtocol.describe(epoch) + "). Type 'activate' to use these files anyway");
            } else {
                promote(nextTerm(), false);
            }
        } else if (reachable.stream().map(PeerConnection::state).filter(MasterCluster::eligible).allMatch(state -> better(state(), state))) {
            campaign(now, reachable);
        }
    }

    /** Nothing from the time before may still be on its way to the disk when a master changes its role. */
    private static boolean isIdle(long now) {
        // shortcut: two seconds for its own last writes, count the running ones if a disk ever needs longer
        return now - demotedAt > GRACE_MILLIS && peers.stream().allMatch(PeerConnection::isIdle);
    }

    private static void follow(PeerConnection other, long now) {
        if (leader != null) {
            leader.unfollow();
            leader = null;
        }
        if (!isIdle(now)) {
            return;
        }
        leader = other;
        synced = false;
        save();
        System.out.println("[MultiPaperMaster] Standby: master " + other + " is active, copying it");
        other.follow(Path.of("replaced-" + now / 1000).toFile(), wasActive || epoch == 0);
    }

    /** Whether a master has the files to become the active one. */
    private static boolean eligible(State state) {
        return state.synced() && state.epoch() >= state.known()
                && (state.epoch() > 0 || state.hasData() || !hasData && peers.stream().filter(PeerConnection::isReachable).noneMatch(peer -> peer.state().hasData()));
    }

    private static boolean better(State one, State two) {
        return one.epoch() != two.epoch() ? one.epoch() > two.epoch() : one.id().compareTo(two.id()) < 0;
    }

    private static void campaign(long now, List<PeerConnection> voters) {
        if (candidateSince != 0 && now - candidateSince < GRACE_MILLIS) {
            return; // still waiting for the votes
        }
        candidateSince = now;
        candidateTerm = term = nextTerm();
        save();
        votes.clear();
        if (isMajority(1)) {
            promote(term, false);
        }
        voters.forEach(voter -> voter.requestVote(candidateTerm, epoch, hasData));
    }

    static synchronized void voted(PeerConnection voter, long votedTerm) {
        if (!active && leader == null && votedTerm == candidateTerm && votedTerm == term && votes.add(voter) && isMajority(votes.size() + 1)) {
            promote(term, false);
        }
    }

    /** One vote per term, and only for a master that has everything this one knows of. */
    private static synchronized boolean voteFor(long newTerm, long candidateEpoch, boolean candidateHasData) {
        if (active || leader != null || newTerm <= term || candidateEpoch < known || !peers.stream().allMatch(PeerConnection::isIdle)
                || candidateEpoch == 0 && hasData && synced) {
            return false;
        }
        term = newTerm;
        save();
        return true;
    }

    private static void promote(long newTerm, boolean withoutOthers) {
        term = newTerm;
        epoch = known = ClusterProtocol.firstEpoch(newTerm);
        synced = true;
        wasActive = true;
        hasData = true;
        forced = false;
        alone = withoutOthers;
        candidateSince = 0;
        candidateTerm = 0;
        lonelySince = 0;
        save();
        CallDataStorageHandler.reload();
        RequestEntityIdBlockHandler.reload();
        settledAt = sawLeader || serversEpoch > 0 ? System.currentTimeMillis() + SETTLE_MILLIS : 0;
        Replication.closeGate();
        active = true;
        openGate();
        System.out.println("[MultiPaperMaster] This master is active now (epoch " + ClusterProtocol.describe(epoch) + ")");
    }

    private static void demote(String reason) {
        active = false;
        withoutLeaderSince = 0;
        sawLeader = false;
        demotedAt = System.currentTimeMillis();
        System.out.println("[MultiPaperMaster] This master is no longer active: " + reason);
        ServerConnection.closeAll(); // first of all, so that nothing is confirmed any more
        Replication.stop();
    }

    /** A standby that had everything is gone: from now on this master knows more than that one. */
    static synchronized void lostCopy() {
        if (!active) {
            return;
        }
        Replication.closeGate();
        epoch++;
        known = epoch;
        try {
            save();
        } catch (UncheckedIOException e) {
            e.printStackTrace();
            demote("it cannot write to its disk");
            return;
        }
        ServerConnection.broadcastAll(new ServerBoundClusterMessage(ClusterProtocol.message(ClusterProtocol.EPOCH, out -> out.writeLong(epoch))));
        Replication.announceEpoch();
        openGate();
    }

    /** Nothing a server sent may be written or confirmed once another master may be the active one. */
    public static void requireActive() {
        if (!active) {
            throw new IllegalStateException("This master is not the active one any more");
        }
    }

    /** The active master could not write something: a standby that has everything can do better. */
    public static synchronized void diskFailed() {
        if (active && Replication.hasCompleteCopy()) {
            synced = false; // its own files miss something now
            demote("it cannot write to its disk");
            try {
                save();
            } catch (UncheckedIOException e) {
                e.printStackTrace();
            }
        }
    }

    /** Before the program ends: closing the connections one by one would look as if the standbys had failed. */
    public static synchronized void stop() {
        stopping = true;
        if (active && hasPeers()) {
            demote("it is being stopped");
        }
    }

    public static void tellEpoch(ServerConnection connection) {
        if (hasPeers()) {
            connection.send(new ServerBoundClusterMessage(ClusterProtocol.message(ClusterProtocol.EPOCH, out -> out.writeLong(epoch))));
        }
    }

    /** Writes are confirmed to the servers while most masters know the current epoch; with two masters the servers do. */
    static synchronized void openGate() {
        if (active && (total() < 3 || alone || isMajority(1 + Replication.countKnowing(epoch)))) {
            Replication.openGate();
        }
    }

    static long epoch() {
        return epoch;
    }

    /** The active master has told this one its epoch; all changes before that have been written here. */
    static synchronized void learn(long newEpoch) {
        known = Math.max(known, newEpoch);
        if (synced) {
            epoch = known;
        }
        save();
    }

    static synchronized void copyComplete(PeerConnection from, long newEpoch) {
        if (leader == from && !synced) {
            synced = true;
            known = epoch = Math.max(known, newEpoch);
            wasActive = false;
            hasData = true;
            save();
            System.out.println("[MultiPaperMaster] This master has a complete copy of " + from + " and can take over");
        }
    }

    /** Console command: use this master although the others cannot confirm that it is right. */
    public static synchronized void activate() {
        if (active) {
            System.out.println("This master is active already");
        } else if (leader != null) {
            System.out.println("Master " + leader + " is active, stop it first");
        } else {
            forced = true;
        }
    }

    public static synchronized void status() {
        System.out.println(describe(state()));
        for (PeerConnection peer : peers) {
            System.out.println("  " + peer + ": " + (!peer.isReachable() ? "not reachable" : describe(peer.state())));
        }
    }

    private static String describe(State state) {
        return (state.active() ? "active" : state.synced() ? "standby, complete copy" : "standby, no complete copy yet") + ", epoch " + ClusterProtocol.describe(state.epoch());
    }

    private static synchronized void serverAsked(long itsEpoch) {
        if (itsEpoch > 0) {
            lastServerLogin = System.currentTimeMillis();
            serversEpoch = Math.max(serversEpoch, itsEpoch);
        }
    }

    private static void hint(String text) {
        if (!text.equals(lastHint)) {
            lastHint = text;
            System.out.println("[MultiPaperMaster] " + text);
        }
    }

    private static void load() {
        Properties properties = new Properties();
        if (Files.exists(STATE_FILE)) {
            try (Reader reader = Files.newBufferedReader(STATE_FILE)) {
                properties.load(reader);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        epoch = Long.parseLong(properties.getProperty("epoch", "0"));
        known = Long.parseLong(properties.getProperty("known", "0"));
        term = Long.parseLong(properties.getProperty("term", "0"));
        synced = Boolean.parseBoolean(properties.getProperty("synced", "true"));
        wasActive = Boolean.parseBoolean(properties.getProperty("was-active", "false"));
        save();
    }

    private static void save() {
        Properties properties = new Properties();
        properties.setProperty("epoch", Long.toString(epoch));
        properties.setProperty("known", Long.toString(known));
        properties.setProperty("term", Long.toString(term));
        properties.setProperty("synced", Boolean.toString(synced));
        properties.setProperty("was-active", Boolean.toString(wasActive));
        Path temporary = Path.of(STATE_FILE + ".new");
        try {
            try (FileOutputStream file = new FileOutputStream(temporary.toFile())) {
                properties.store(file, "Written by the master, do not change");
                file.getFD().sync(); // a vote must not be forgotten when the power fails
            }
            Files.move(temporary, STATE_FILE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    // ------------------------------------------------------------------------------------------ messages of a client

    /** The login of one connection at this master. */
    public static final class Session {
        private byte[] clientNonce;
        private byte[] masterNonce;
        private byte kind;
        private String name = "";
        private long serverEpoch;
        private boolean loggedIn;

        /** Whether a message other than those of this class may be handled. */
        public boolean mayPass() {
            return active && (loggedIn ? kind == ClusterProtocol.KIND_SERVER : MasterConfig.password.isEmpty());
        }

        public String refusal() {
            return !active ? "this master is not the active one" : "no or wrong password";
        }

        public void handle(ServerConnection connection, byte[] payload) throws IOException {
            DataInputStream in = ClusterProtocol.read(payload);
            byte type = in.readByte();
            if (type == ClusterProtocol.HANDSHAKE && masterNonce == null) {
                clientNonce = ClusterProtocol.readBytes(in);
                kind = in.readByte();
                name = in.readUTF();
                serverEpoch = in.readLong();
                masterNonce = ClusterProtocol.nonce();
                sendStatus(connection, ClusterProtocol.masterProof(MasterConfig.password, clientNonce, masterNonce));
            } else if (type == ClusterProtocol.LOGIN && masterNonce != null && !loggedIn) {
                loggedIn = ClusterProtocol.matches(ClusterProtocol.clientProof(MasterConfig.password, clientNonce, masterNonce, name), ClusterProtocol.readBytes(in));
                if (!loggedIn) {
                    System.out.println("[MultiPaperMaster] Refused " + connection.getAddress() + " (" + name + "): wrong password");
                    connection.getChannel().close();
                } else if (kind == ClusterProtocol.KIND_SERVER) {
                    serverAsked(serverEpoch);
                }
            } else if (loggedIn && kind == ClusterProtocol.KIND_MASTER) {
                switch (type) {
                    case ClusterProtocol.STATUS_REQUEST -> sendStatus(connection, new byte[0]);
                    case ClusterProtocol.REPLICATE -> {
                        if (active) {
                            Replication.add(connection);
                        }
                    }
                    case ClusterProtocol.ACKNOWLEDGE -> Replication.confirmed(connection, in.readLong());
                    case ClusterProtocol.WANT -> Replication.wanted(connection, in.readUTF());
                    case ClusterProtocol.SYNCED -> Replication.synced(connection);
                    case ClusterProtocol.VOTE_REQUEST -> {
                        long newTerm = in.readLong();
                        if (voteFor(newTerm, in.readLong(), in.readBoolean())) {
                            connection.send(new ServerBoundClusterMessage(ClusterProtocol.message(ClusterProtocol.VOTE, out -> out.writeLong(newTerm))));
                        }
                    }
                    default -> throw new IOException("Unexpected message " + type);
                }
            } else {
                System.out.println("[MultiPaperMaster] Refused " + connection.getAddress() + ": unexpected message " + type);
                connection.getChannel().close();
            }
        }

        private void sendStatus(ServerConnection connection, byte[] proof) {
            connection.send(new ServerBoundClusterMessage(ClusterProtocol.message(ClusterProtocol.STATUS, out -> {
                ClusterProtocol.writeBytes(out, masterNonce);
                ClusterProtocol.writeBytes(out, proof);
                state().write(out);
            })));
        }
    }
}
