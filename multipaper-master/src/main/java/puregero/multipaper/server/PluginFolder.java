package puregero.multipaper.server;

import puregero.multipaper.server.cluster.MasterCluster;
import puregero.multipaper.server.cluster.Replication;

import java.io.File;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.Map;

/**
 * Plugins for all servers: every server downloads the jars in {@code synced-server-files/plugins} when it starts. This
 * watches the folder, as jars are put there by hand, and passes changes on to the standby masters.
 */
public class PluginFolder {

    private static final File FOLDER = new File("synced-server-files", "plugins");
    private static final long INTERVAL_MILLIS = 5000;

    private record Version(long lastModified, long size) {
    }

    public static void watch() {
        FOLDER.mkdirs();
        Thread thread = new Thread(PluginFolder::run, "MultiPaper-Plugins");
        thread.setDaemon(true);
        thread.start();
    }

    private static void run() {
        Map<String, Version> known = null;
        Map<String, Version> last = Map.of();
        while (true) {
            try {
                Thread.sleep(INTERVAL_MILLIS);
                Map<String, Version> now = scan();
                if (!MasterCluster.isActive()) {
                    known = null; // the active master decides what is in here
                } else if (known == null) {
                    known = now; // standby masters get these with the first copy
                } else {
                    update(known, last, now);
                }
                last = now;
            } catch (InterruptedException e) {
                return;
            } catch (Exception e) {
                e.printStackTrace();
            }
        }
    }

    private static void update(Map<String, Version> known, Map<String, Version> last, Map<String, Version> now) throws Exception {
        for (Map.Entry<String, Version> entry : now.entrySet()) {
            // Only when it has not changed since the last look, it may still be being copied here
            if (!entry.getValue().equals(known.get(entry.getKey())) && entry.getValue().equals(last.get(entry.getKey()))) {
                File file = new File(FOLDER, entry.getKey());
                FileLocker.locked(file, () -> Replication.file(file, Files.readAllBytes(file.toPath())));
                known.put(entry.getKey(), entry.getValue());
                System.out.println("[MultiPaperMaster] Plugin " + entry.getKey() + " is new or has changed, servers load it when they are restarted");
            }
        }
        for (String name : known.keySet().toArray(String[]::new)) {
            if (!now.containsKey(name)) {
                File file = new File(FOLDER, name);
                FileLocker.locked(file, () -> Replication.deleted(file));
                known.remove(name);
                System.out.println("[MultiPaperMaster] Plugin " + name + " has been removed, servers run without it when they are restarted");
            }
        }
    }

    private static Map<String, Version> scan() {
        Map<String, Version> versions = new HashMap<>();
        File[] files = FOLDER.listFiles((directory, name) -> name.endsWith(".jar"));
        for (File file : files == null ? new File[0] : files) {
            versions.put(file.getName(), new Version(file.lastModified(), file.length()));
        }
        return versions;
    }
}
