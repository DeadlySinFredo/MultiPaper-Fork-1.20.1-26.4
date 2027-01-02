package puregero.multipaper.server.handlers;

import puregero.multipaper.mastermessagingprotocol.messages.masterbound.RequestEntityIdBlock;
import puregero.multipaper.mastermessagingprotocol.messages.serverbound.IntegerPairMessageReply;
import puregero.multipaper.server.FileLocker;
import puregero.multipaper.server.ServerConnection;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

public class RequestEntityIdBlockHandler {
    private static final int BLOCK_SIZE = Integer.getInteger("entityid.block.size", 4096);
    private static AtomicInteger lastBlock = null;
    private static volatile boolean queueLastBlockSave = true;
    private static CompletableFuture<Void> lastBlockWriteInProgress = CompletableFuture.completedFuture(null);

    static {
        Runtime.getRuntime().addShutdownHook(new Thread(RequestEntityIdBlockHandler::saveLastBlock));
    }

    public static void handle(ServerConnection connection, RequestEntityIdBlock message) {
        if (lastBlock == null) {
            loadLastBlock();
        }

        int blockStart = lastBlock.getAndAdd(BLOCK_SIZE);
        connection.sendReply(new IntegerPairMessageReply(blockStart, blockStart + BLOCK_SIZE), message);

        queueLastBlockSave = true;
        if (lastBlockWriteInProgress.isDone()) {
            lastBlockWriteInProgress = lastBlockWriteInProgress.thenRunAsync(RequestEntityIdBlockHandler::saveLastBlock);
        }
    }

    /** This master takes over: the last blocks the other one gave away may not have arrived here, so skip some. */
    public static synchronized void reload() {
        lastBlock = null;
        loadLastBlock();
        lastBlock.addAndGet(16 * BLOCK_SIZE);
    }

    private static synchronized void loadLastBlock() {
        if (lastBlock != null) {
            // Already been loaded by another thread
            return;
        }

        try {
            String str = Files.readString(Path.of("lastblock.txt"));
            lastBlock = new AtomicInteger(Integer.parseInt(str));
            return;
        } catch (NoSuchFileException ignored) {
        } catch (Exception e) {
            e.printStackTrace();
        }

        // Not 0: Minecraft 26.2 takes the id 0 for "no id yet" and rejects the player who gets it.
        lastBlock = new AtomicInteger(1);
    }

    private static synchronized void saveLastBlock() {
        if (queueLastBlockSave && lastBlock != null && puregero.multipaper.server.cluster.MasterCluster.isActive()) {
            queueLastBlockSave = false;
            try {
                FileLocker.writeBytes(new java.io.File("lastblock.txt"), Integer.toString(lastBlock.get()).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            } catch (IOException e) {
                e.printStackTrace();
            }
        }

        if (queueLastBlockSave && lastBlock != null && puregero.multipaper.server.cluster.MasterCluster.isActive()) {
            // Has been requeued during the I/O operation
            saveLastBlock();
        }
    }
}
