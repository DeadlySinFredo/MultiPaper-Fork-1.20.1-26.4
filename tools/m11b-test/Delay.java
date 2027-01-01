import java.io.*;
import java.net.*;
import java.util.concurrent.*;

/** usage: java Delay.java <ms> <port>:<host>:<port>... - passes TCP connections on and holds everything back for some ms in each direction, like a line to another data centre */
public class Delay {
    record Part(long at, byte[] data) {}

    public static void main(String[] args) throws Exception {
        long nanos = Long.parseLong(args[0]) * 1_000_000;
        for (int i = 1; i < args.length; i++) {
            String[] p = args[i].split(":");
            ServerSocket server = new ServerSocket(Integer.parseInt(p[0]));
            new Thread(() -> {
                while (true) {
                    try {
                        Socket in = server.accept(), out = new Socket(p[1], Integer.parseInt(p[2]));
                        in.setTcpNoDelay(true); out.setTcpNoDelay(true);
                        pass(in, out, nanos); pass(out, in, nanos);
                    } catch (IOException e) { System.out.println(p[1] + ": " + e); }
                }
            }).start();
        }
    }

    static void pass(Socket from, Socket to, long nanos) {
        BlockingQueue<Part> queue = new LinkedBlockingQueue<>();
        new Thread(() -> {
            byte[] b = new byte[65536];
            try { for (int n; (n = from.getInputStream().read(b)) >= 0; ) queue.add(new Part(System.nanoTime() + nanos, java.util.Arrays.copyOf(b, n))); } catch (IOException e) { }
            queue.add(new Part(System.nanoTime() + nanos, null));
        }).start();
        new Thread(() -> {
            try (from; to) {
                for (Part p; (p = queue.take()).data != null; to.getOutputStream().write(p.data)) TimeUnit.NANOSECONDS.sleep(p.at - System.nanoTime());
            } catch (IOException | InterruptedException e) { }
        }).start();
    }
}
