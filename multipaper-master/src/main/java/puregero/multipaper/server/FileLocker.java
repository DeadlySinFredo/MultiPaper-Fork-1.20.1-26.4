package puregero.multipaper.server;

import puregero.multipaper.server.cluster.MasterCluster;
import puregero.multipaper.server.cluster.Replication;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.concurrent.CompletableFuture;

/**
 * Put any files being written into a hashmap, and if they're read while they're
 * being written, return the bytes that are being written instead of reading
 * from the file.
 */
public class FileLocker {

    private static final HashMap<File, byte[]> beingWritten = new HashMap<>();
    private static final HashMap<File, CompletableFuture<Void>> locks = new HashMap<>();

    public static CompletableFuture<CompletableFuture<Void>> createLockAsync(File file) {
        synchronized (locks) {
            // Each one waits for the one before it, so that they get the lock in the order they asked for it
            CompletableFuture<Void> lock = new CompletableFuture<>();
            CompletableFuture<Void> previous = locks.put(file, lock);

            lock.thenRun(() -> {
                synchronized (locks) {
                    locks.remove(file, lock);
                }
            });

            return previous == null ? CompletableFuture.completedFuture(lock) : previous.thenApply(value -> lock);
        }
    }

    public static byte[] readBytes(File file) throws IOException {
        synchronized (beingWritten) {
            if (beingWritten.containsKey(file)) {
                return beingWritten.get(file);
            }
        }

        return !file.isFile() ? new byte[0] : Files.readAllBytes(file.toPath());
    }

    private static final HashMap<File, CompletableFuture<Void>> queues = new HashMap<>();

    /** Runs the tasks of a file one after the other in the order they came in, so that the newest version is written last. */
    public static void inOrder(File file, Runnable task) {
        synchronized (queues) {
            CompletableFuture<Void> last = queues.getOrDefault(file, CompletableFuture.completedFuture(null)).handle((done, error) -> null).thenRunAsync(task);
            queues.put(file, last);
            last.whenComplete((done, error) -> {
                if (error != null && MasterCluster.isActive()) {
                    error.printStackTrace();
                }
                synchronized (queues) {
                    queues.remove(file, last);
                }
            });
        }
    }

    public static void writeBytes(File file, byte[] bytes) throws IOException {
        writeBytes(file, bytes, 0);
    }

    /** @param lastModified the time the file gets, or 0 for now */
    public static void writeBytes(File file, byte[] bytes, long lastModified) throws IOException {
        try {
            write(file, bytes, lastModified, false);
        } catch (IOException e) {
            MasterCluster.diskFailed();
            throw e;
        }
    }

    /** Writes what the active master has sent to this standby. */
    public static void writeCopy(File file, byte[] bytes, long lastModified) throws IOException {
        write(file, bytes, lastModified, true);
    }

    private static void write(File file, byte[] bytes, long lastModified, boolean copy) throws IOException {
        synchronized (beingWritten) {
            while (beingWritten.containsKey(file)) {
                try {
                    // Wait 1 millisecond for file to finish being written
                    beingWritten.wait(1);
                } catch (InterruptedException e) {
                    throw new RuntimeException(e);
                }
            }

            beingWritten.put(file, bytes);
        }

        CompletableFuture<?>[] copied = new CompletableFuture[1];

        try {
            file.getAbsoluteFile().getParentFile().mkdirs();
            locked(file, () -> {
                if (!copy) {
                    MasterCluster.requireActive();
                }
                safeWrite(file, bytes);
                if (lastModified != 0) {
                    file.setLastModified(lastModified);
                }
                copied[0] = copy ? CompletableFuture.completedFuture(null) : Replication.file(file, bytes);
            });
        } finally {
            synchronized (beingWritten) {
                beingWritten.remove(file);
            }
        }

        // Confirmed to the server only when the standby masters have it as well
        copied[0].join();
    }

    public interface FileAction {
        void run() throws IOException;
    }

    private static final Object[] ORDER = java.util.stream.IntStream.range(0, 64).mapToObj(i -> new Object()).toArray();

    /** The standby masters get the versions of a file in the order in which they are written here. */
    public static void locked(File file, FileAction action) throws IOException {
        synchronized (ORDER[Math.floorMod(file.getAbsoluteFile().toPath().normalize().hashCode(), ORDER.length)]) {
            action.run();
        }
    }

    private static void safeWrite(File file, byte[] bytes) throws IOException {
        File newFile = new File(file.getAbsoluteFile().getParentFile(), file.getName() + "_new");
        File oldFile = new File(file.getAbsoluteFile().getParentFile(), file.getName() + "_old");

        Files.write(newFile.toPath(), bytes);
        safeReplaceFile(file.toPath(), newFile.toPath(), oldFile.toPath());
    }

    private static void safeReplaceFile(Path file, Path newFile, Path oldFile) throws IOException {
        if (Files.exists(file)) {
            Files.move(file, oldFile, StandardCopyOption.REPLACE_EXISTING);
        }

        Files.move(newFile, file, StandardCopyOption.REPLACE_EXISTING);

        if (Files.exists(oldFile)) {
            Files.delete(oldFile);
        }
    }
}
