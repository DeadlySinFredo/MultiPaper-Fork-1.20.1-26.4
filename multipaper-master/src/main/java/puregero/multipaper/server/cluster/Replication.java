package puregero.multipaper.server.cluster;

import puregero.multipaper.mastermessagingprotocol.ClusterProtocol;
import puregero.multipaper.mastermessagingprotocol.messages.serverbound.ServerBoundClusterMessage;
import puregero.multipaper.server.FileLocker;
import puregero.multipaper.server.ServerConnection;
import puregero.multipaper.server.util.RegionFile;
import puregero.multipaper.server.util.RegionFileCache;

import java.io.DataInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.file.FileSystemLoopException;
import java.nio.file.FileVisitOption;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.CRC32;

/**
 * Keeps the standby masters' files equal to the active one's. Every write goes to them in the order it happens here,
 * and is only confirmed to the server once they have it too. A new standby additionally gets every file that differs.
 */
public final class Replication {

    private static final byte FILE = 1;
    private static final byte CHUNK = 2;
    private static final byte OFFER = 3;
    private static final byte REGION_START = 4;
    private static final byte DONE = 5;
    private static final byte END = 6;
    static final byte EPOCH = 7;
    static final byte COMPLETE = 8;
    private static final byte DELETE = 9;

    /** Files a standby asks for at the same time, the active master keeps them in memory. */
    private static final int WANTED_AT_ONCE = 4;
    /** More than this for one standby that does not keep up would fill the memory. */
    private static final long MAX_BACKLOG = Math.min(256L << 20, Runtime.getRuntime().maxMemory() / 4);

    private static final Pattern REGION = Pattern.compile("r\\.(-?\\d+)\\.(-?\\d+)\\.mca");
    private static final Pattern PRIVATE = Pattern.compile("master\\.properties|master-state\\.properties.*|session\\.lock|.*\\.mcc|.*\\.(jar|log|gz|tmp)|.*_(new|old)");
    /** What only a world or the synced files can be; anything else on a standby is not touched. */
    private static final Pattern WORLD_FILE = Pattern.compile("synced-server-files/.*|.+/(region|entities|poi|playerdata|players|stats|advancements|data)/.*");
    private static final Path ROOT = Path.of("").toAbsolutePath().normalize();

    private static final Map<ServerConnection, Replica> replicas = new ConcurrentHashMap<>();
    /** Done while writes may be confirmed, see {@link MasterCluster#openGate}. */
    private static volatile CompletableFuture<Void> gate = CompletableFuture.completedFuture(null);
    private static boolean open = true;

    private Replication() {
    }

    // ---------------------------------------------------------------------------------------------------- active side

    private static final class Replica {
        private final ServerConnection connection;
        private final Map<Long, CompletableFuture<Boolean>> unconfirmed = new ConcurrentHashMap<>();
        /** False, once this master has noted that the standby is gone. */
        private final CompletableFuture<Boolean> gone = new CompletableFuture<>();
        private long sequence;
        private boolean dropped;
        private volatile boolean synced;
        private volatile long knownEpoch;

        private Replica(ServerConnection connection) {
            this.connection = connection;
        }

        /** The result is true once the standby has it, or false once it does not count as a copy any more. */
        private CompletableFuture<Boolean> send(byte operation, ClusterProtocol.Writer writer) {
            if (connection.getChannel().bytesBeforeWritable() > MAX_BACKLOG) {
                drop("it does not keep up");
            }
            return enqueue(operation, writer);
        }

        private synchronized CompletableFuture<Boolean> enqueue(byte operation, ClusterProtocol.Writer writer) {
            if (dropped) {
                return gone.copy(); // the caller may give it a timeout
            }
            long id = ++sequence;
            CompletableFuture<Boolean> confirmed = new CompletableFuture<>();
            unconfirmed.put(id, confirmed);
            connection.send(new ServerBoundClusterMessage(ClusterProtocol.message(ClusterProtocol.OPERATION, out -> {
                out.writeLong(id);
                out.writeByte(operation);
                writer.write(out);
            })));
            return confirmed;
        }

        private void drop(String reason) {
            boolean wasSynced;
            synchronized (this) {
                if (dropped) {
                    return;
                }
                dropped = true;
                wasSynced = synced;
            }
            System.out.println("[MultiPaperMaster] Standby master " + connection.getAddress() + " is no longer a copy of this one: " + reason);
            connection.getChannel().close();
            try {
                if (wasSynced) {
                    MasterCluster.lostCopy();
                }
            } finally {
                // Only now, with the new epoch, may anything be confirmed without this standby. In another thread, because
                // what waits for it may need locks that somebody holds who waits for this one
                replicas.remove(connection);
                CompletableFuture.runAsync(() -> {
                    gone.complete(false);
                    unconfirmed.values().forEach(future -> future.complete(false));
                    unconfirmed.clear();
                });
            }
        }

        private void tellEpoch() {
            long epoch = MasterCluster.epoch();
            enqueue(EPOCH, out -> out.writeLong(epoch)).thenAccept(confirmed -> {
                if (confirmed) {
                    knownEpoch = Math.max(knownEpoch, epoch);
                    MasterCluster.openGate();
                }
            });
        }
    }

    public static void add(ServerConnection connection) {
        Replica replica = new Replica(connection);
        if (replicas.putIfAbsent(connection, replica) != null) {
            return;
        }
        replica.tellEpoch();
        System.out.println("[MultiPaperMaster] Copying to standby master " + connection.getAddress());
        Thread thread = new Thread(() -> offerEverything(replica), "MultiPaper-Copy");
        thread.setDaemon(true);
        thread.start();
    }

    public static void remove(ServerConnection connection) {
        Replica replica = replicas.get(connection);
        if (replica != null) {
            replica.drop("connection closed");
        }
    }

    public static void confirmed(ServerConnection connection, long sequence) {
        Replica replica = replicas.get(connection);
        CompletableFuture<Boolean> future = replica == null ? null : replica.unconfirmed.remove(sequence);
        if (future != null) {
            future.complete(true);
        }
    }

    public static void synced(ServerConnection connection) {
        Replica replica = replicas.get(connection);
        if (replica != null) {
            synchronized (replica) {
                // From here on writes wait for it, and it only counts itself as complete when everything before has arrived
                replica.synced = true;
                replica.enqueue(COMPLETE, out -> out.writeLong(MasterCluster.epoch()));
            }
            System.out.println("[MultiPaperMaster] Standby master " + connection.getAddress() + " has a complete copy and can take over");
        }
    }

    static void announceEpoch() {
        replicas.values().forEach(Replica::tellEpoch);
    }

    static int countKnowing(long epoch) {
        return (int) replicas.values().stream().filter(replica -> replica.knownEpoch >= epoch).count();
    }

    static synchronized void closeGate() {
        if (open) {
            open = false;
            gate = new CompletableFuture<>();
        }
    }

    static synchronized void openGate() {
        open = true;
        gate.completeAsync(() -> null);
    }

    static boolean hasCompleteCopy() {
        return replicas.values().stream().anyMatch(replica -> replica.synced);
    }

    private static void awaitWritable(Replica replica) throws InterruptedException {
        while (!replica.connection.getChannel().isWritable() && replica.connection.getChannel().isActive()) {
            Thread.sleep(5); // do not pile the world up in memory
        }
    }

    /** This master is not the active one any more; the servers have been disconnected already. */
    static void stop() {
        replicas.values().forEach(replica -> replica.drop("this master is a standby now"));
        openGate();
    }

    /** Sends a file that has just been written; call it with the lock of the file held. */
    public static CompletableFuture<Void> file(File file, byte[] data) {
        return publish(FILE, file, out -> {
            out.writeLong(file.lastModified());
            ClusterProtocol.writeBytes(out, data);
        });
    }

    /** Deletes a file on the standby masters that has been deleted here. */
    public static CompletableFuture<Void> deleted(File file) {
        return publish(DELETE, file, out -> { });
    }

    /** Sends a chunk that has just been written; call it in the task of its region file, so that the order is kept. */
    public static CompletableFuture<Void> chunk(File directory, int cx, int cz, byte[] data) {
        return publish(CHUNK, directory, out -> {
            out.writeInt(cx);
            out.writeInt(cz);
            ClusterProtocol.writeBytes(out, data);
        });
    }

    private static CompletableFuture<Void> publish(byte operation, File file, ClusterProtocol.Writer writer) {
        if (!MasterCluster.hasPeers()) {
            return CompletableFuture.completedFuture(null);
        }
        if (!MasterCluster.isActive()) {
            return CompletableFuture.failedFuture(new IllegalStateException("This master is not the active one any more"));
        }
        String path = relative(file);
        List<CompletableFuture<Boolean>> waiting = new ArrayList<>();
        for (Replica replica : replicas.values()) {
            CompletableFuture<Boolean> confirmed = replica.send(operation, out -> {
                out.writeUTF(path);
                writer.write(out);
            });
            if (replica.synced) {
                waiting.add(confirmed.orTimeout(MasterConfig.timeoutMillis, TimeUnit.MILLISECONDS).exceptionallyCompose(timeout -> {
                    replica.drop("no confirmation for " + MasterConfig.timeoutMillis / 1000 + " s");
                    return replica.gone;
                }));
            }
        }
        return CompletableFuture.allOf(waiting.toArray(new CompletableFuture[0])).thenCompose(done -> gate);
    }

    private static void offerEverything(Replica replica) {
        try {
            for (Path path : files()) {
                awaitWritable(replica);
                if (replicas.get(replica.connection) != replica) {
                    return;
                }
                File file = path.toFile();
                Matcher region = REGION.matcher(file.getName());
                if (region.matches()) {
                    region(file, region).submitTask(open -> {
                        replica.send(OFFER, offer(file, hash(open, region)));
                        return null;
                    }).join();
                } else {
                    FileLocker.locked(file, () -> {
                        if (file.isFile()) {
                            replica.send(OFFER, offer(file, hash(Files.readAllBytes(file.toPath()))));
                        }
                    });
                }
            }
            replica.send(END, out -> { });
        } catch (Exception e) {
            e.printStackTrace();
            replica.drop("copying failed: " + e);
        }
    }

    private static ClusterProtocol.Writer offer(File file, long hash) {
        return out -> {
            out.writeUTF(relative(file));
            out.writeLong(hash);
        };
    }

    /** The standby has another version of a file it was offered. */
    public static void wanted(ServerConnection connection, String path) {
        Replica replica = replicas.get(connection);
        if (replica == null) {
            return;
        }
        CompletableFuture.runAsync(() -> {
            try {
                awaitWritable(replica);
                File file = resolve(path);
                Matcher region = REGION.matcher(file.getName());
                if (region.matches()) {
                    int rx = Integer.parseInt(region.group(1));
                    int rz = Integer.parseInt(region.group(2));
                    region(file, region).submitTask(open -> {
                        replica.send(REGION_START, out -> out.writeUTF(path));
                        for (int i = 0; i < 1024; i++) {
                            int cx = (rx << 5) + (i & 31);
                            int cz = (rz << 5) + (i >> 5);
                            byte[] data = open.getDeflatedBytes(cx, cz);
                            if (data != null) {
                                replica.send(CHUNK, out -> {
                                    out.writeUTF(relative(file.getParentFile()));
                                    out.writeInt(cx);
                                    out.writeInt(cz);
                                    ClusterProtocol.writeBytes(out, data);
                                });
                            } else if (open.hasChunk(cx, cz)) {
                                System.out.println("[MultiPaperMaster] Chunk " + cx + "," + cz + " in " + path + " cannot be read, the standby does not get it");
                            }
                        }
                        replica.send(DONE, out -> out.writeUTF(path));
                        return null;
                    }).join();
                } else {
                    FileLocker.locked(file, () -> {
                        if (file.isFile()) { // else deleted in the meantime
                            byte[] data = Files.readAllBytes(file.toPath());
                            replica.send(FILE, out -> {
                                out.writeUTF(path);
                                out.writeLong(file.lastModified());
                                ClusterProtocol.writeBytes(out, data);
                            });
                        }
                        replica.send(DONE, out -> out.writeUTF(path));
                    });
                }
            } catch (Exception e) {
                e.printStackTrace();
                replica.drop("copying " + path + " failed: " + e);
            }
        });
    }

    // --------------------------------------------------------------------------------------------------- standby side

    /** What a standby still waits for. Used by one thread only. */
    static final class Receiver {
        private final Set<String> offered = new HashSet<>();
        private final Set<String> wanted = new HashSet<>();
        private final Queue<String> notAskedFor = new ArrayDeque<>();
        private final File backup;
        private final boolean keepReplaced;
        private boolean offeredAll;

        Receiver(File backup, boolean keepReplaced) {
            this.backup = backup;
            this.keepReplaced = keepReplaced;
        }

        /** The path of a file to ask for now, or null. */
        String nextWanted() {
            return wanted.size() - notAskedFor.size() < WANTED_AT_ONCE ? notAskedFor.poll() : null;
        }

        void apply(byte operation, DataInputStream in) throws IOException {
            String path = operation == END ? null : in.readUTF();
            switch (operation) {
                case FILE -> {
                    long lastModified = in.readLong();
                    File file = resolve(path);
                    keep(file, path);
                    offered.add(path);
                    FileLocker.writeCopy(file, ClusterProtocol.readBytes(in), lastModified);
                }
                case CHUNK -> {
                    int cx = in.readInt();
                    int cz = in.readInt();
                    offered.add(path + "/r." + (cx >> 5) + "." + (cz >> 5) + ".mca");
                    RegionFileCache.storeChunk(resolve(path), cx, cz, ClusterProtocol.readBytes(in));
                }
                case OFFER -> {
                    offered.add(path);
                    if (hashOf(resolve(path)) != in.readLong()) {
                        wanted.add(path);
                        notAskedFor.add(path);
                    }
                }
                case REGION_START -> {
                    File file = resolve(path);
                    RegionFileCache.close(file);
                    keep(file, path);
                    Files.deleteIfExists(file.toPath());
                }
                case DONE -> wanted.remove(path);
                case DELETE -> FileLocker.locked(resolve(path), () -> Files.deleteIfExists(resolve(path).toPath()));
                case END -> {
                    offeredAll = true;
                    putAside();
                }
                default -> throw new IOException("Unknown operation " + operation);
            }
        }

        boolean isComplete() {
            return offeredAll && wanted.isEmpty();
        }

        private void keep(File file, String path) throws IOException {
            if (keepReplaced && wanted.contains(path) && file.isFile()) {
                Path target = backup.toPath().resolve(path);
                Files.createDirectories(target.getParent());
                Files.copy(file.toPath(), target, StandardCopyOption.REPLACE_EXISTING);
                Matcher region = REGION.matcher(file.getName());
                for (int i = 0; region.matches() && i < 1024; i++) { // very large chunks have their own files
                    String large = "c." + ((Integer.parseInt(region.group(1)) << 5) + (i & 31)) + "." + ((Integer.parseInt(region.group(2)) << 5) + (i >> 5)) + ".mcc";
                    Path source = file.toPath().resolveSibling(large);
                    if (Files.exists(source)) {
                        Files.copy(source, target.resolveSibling(large), StandardCopyOption.REPLACE_EXISTING);
                    }
                }
            }
        }

        /** World files the active master does not have would come back to life when this one takes over. */
        private void putAside() throws IOException {
            int count = 0;
            for (Path file : files()) {
                String path = relative(file.toFile());
                if (!offered.contains(path) && WORLD_FILE.matcher(path).matches()) {
                    RegionFileCache.close(file.toFile());
                    Path target = backup.toPath().resolve(path);
                    Files.createDirectories(target.getParent());
                    Files.move(file, target, StandardCopyOption.REPLACE_EXISTING);
                    count++;
                }
            }
            if (count > 0) {
                System.out.println("[MultiPaperMaster] " + count + " files the active master does not have are in " + backup + " now");
            }
        }
    }

    // --------------------------------------------------------------------------------------------------------- files

    /** Worlds and files that belong to the cluster, but nothing that belongs to this master only. */
    private static List<Path> files() throws IOException {
        List<Path> files = new ArrayList<>();
        Files.walkFileTree(ROOT, EnumSet.of(FileVisitOption.FOLLOW_LINKS), Integer.MAX_VALUE, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path directory, BasicFileAttributes attributes) {
                String name = directory.equals(ROOT) ? "" : directory.getFileName().toString();
                return directory.equals(ROOT) || !(directory.getParent().equals(ROOT) && (name.equals("logs") || name.equals("lost+found") || name.startsWith("replaced-") || name.startsWith(".")))
                        ? FileVisitResult.CONTINUE : FileVisitResult.SKIP_SUBTREE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                if (attributes.isRegularFile() && (!PRIVATE.matcher(file.getFileName().toString()).matches() || file.startsWith(ROOT.resolve("synced-server-files")))) {
                    files.add(file);
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException exception) throws IOException {
                if (exception instanceof NoSuchFileException || exception instanceof FileSystemLoopException) {
                    return FileVisitResult.CONTINUE; // gone in the meantime, or a link to a directory above it
                }
                throw exception; // a copy without this file would not be complete
            }
        });
        return files;
    }

    static boolean hasWorld() {
        try (var paths = Files.find(ROOT, 3, (path, attributes) -> path.getFileName() != null && path.getFileName().toString().equals("level.dat"))) {
            return paths.findAny().isPresent();
        } catch (IOException e) {
            return false;
        }
    }

    private static String relative(File file) {
        return ROOT.relativize(file.toPath().toAbsolutePath().normalize()).toString().replace(File.separatorChar, '/');
    }

    private static File resolve(String path) throws IOException {
        Path resolved = ROOT.resolve(path).normalize();
        if (!resolved.startsWith(ROOT) || resolved.equals(ROOT) || (PRIVATE.matcher(resolved.getFileName().toString()).matches() && !resolved.startsWith(ROOT.resolve("synced-server-files")))) {
            throw new IOException("Not a file of the worlds: " + path);
        }
        return resolved.toFile();
    }

    private static RegionFile region(File file, Matcher name) {
        return RegionFileCache.getRegionFile(file.getParentFile(), Integer.parseInt(name.group(1)) << 5, Integer.parseInt(name.group(2)) << 5);
    }

    private static long hashOf(File file) throws IOException {
        if (!file.isFile()) {
            return -1;
        }
        Matcher region = REGION.matcher(file.getName());
        return region.matches() ? region(file, region).submitTask(open -> hash(open, region)).join() : hash(Files.readAllBytes(file.toPath()));
    }

    private static long hash(byte[] data) {
        CRC32 crc = new CRC32();
        crc.update(data);
        return crc.getValue() << 24 ^ data.length;
    }

    /** The chunks count, not where they are in the file. */
    private static long hash(RegionFile open, Matcher name) {
        CRC32 crc = new CRC32();
        long length = 0;
        for (int i = 0; i < 1024; i++) {
            byte[] data = open.getDeflatedBytes((Integer.parseInt(name.group(1)) << 5) + (i & 31), (Integer.parseInt(name.group(2)) << 5) + (i >> 5));
            crc.update(i);
            crc.update(i >> 8);
            if (data != null) {
                crc.update(data);
                length += data.length;
            }
        }
        return crc.getValue() << 24 ^ length;
    }
}
