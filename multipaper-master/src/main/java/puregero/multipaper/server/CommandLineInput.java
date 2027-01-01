package puregero.multipaper.server;

import java.util.Scanner;

public class CommandLineInput {

    public boolean run() {
        Scanner scanner = new Scanner(System.in);

        while (scanner.hasNextLine()) {
            String line = scanner.nextLine();

            if (line.equalsIgnoreCase("shutdown")) {
                System.out.println("Shutting down servers...");
                ServerConnection.shutdownAndWait();
                System.out.println("Shutdown complete");
                return true;
            } else if (line.equalsIgnoreCase("exit")) {
                System.out.println("Exiting...");
                return true;
            } else if (line.equalsIgnoreCase("masters")) {
                puregero.multipaper.server.cluster.MasterCluster.status();
            } else if (line.equalsIgnoreCase("activate")) {
                puregero.multipaper.server.cluster.MasterCluster.activate();
            } else if (line.equalsIgnoreCase("threaddump")) {
                System.out.println("Printing thread dump...");
                for (Thread thread : Thread.getAllStackTraces().keySet()) {
                    System.out.println();
                    System.out.println(thread.getName() + " " + thread.getState());
                    for (StackTraceElement element : thread.getStackTrace()) {
                        System.out.println("    " + element);
                    }
                }
            } else {
                System.out.println("Unknown command, use 'shutdown' to shutdown all servers 'exit' to stop just this master server or 'masters' to see all masters");
            }
        }

        // No command line detected
        return false;
    }

}
