package spike;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

public final class EchoClient {
    public static void main(String[] args) throws Exception {
        String host = args[0];
        int port = Integer.parseInt(args[1]);
        int conns = Integer.parseInt(args[2]);
        int seconds = Integer.parseInt(args[3]);

        byte[] payloadBytes = new byte[100];
        Arrays.fill(payloadBytes, (byte) 'x');
        payloadBytes[99] = '\n';
        String payload = new String(payloadBytes, 0, 100);

        List<Socket> sockets = new ArrayList<>(conns);
        List<BufferedReader> readers = new ArrayList<>(conns);
        List<BufferedWriter> writers = new ArrayList<>(conns);
        for (int i = 0; i < conns; i++) {
            Socket s = new Socket();
            s.connect(new InetSocketAddress(host, port));
            s.setTcpNoDelay(true);
            sockets.add(s);
            readers.add(new BufferedReader(new InputStreamReader(s.getInputStream())));
            writers.add(new BufferedWriter(new OutputStreamWriter(s.getOutputStream())));
        }
        System.out.println("connected " + conns);
        Thread.sleep(2000); // let server settle before measurement window

        AtomicLong count = new AtomicLong();
        List<long[]> rtts = java.util.Collections.synchronizedList(new ArrayList<>());
        long deadline = System.nanoTime() + seconds * 1_000_000_000L;

        System.err.println("TRACE deadline-set");
        Thread[] workers = new Thread[Math.min(conns, 64)];
        for (int w = 0; w < workers.length; w++) {
            final int start = w;
            workers[w] = Thread.ofVirtual().unstarted(() -> {
                for (int i = start; i < conns; i += workers.length) {
                    try {
                        while (System.nanoTime() < deadline) {
                            long t0 = System.nanoTime();
                            writers.get(i).write(payload);
                            writers.get(i).flush();
                            String echo = readers.get(i).readLine();
                            long t1 = System.nanoTime();
                            if (echo == null) { System.err.println("TRACE eof conn=" + i); return; }
                            if (count.incrementAndGet() % 10000 == 0)
                                System.err.println("TRACE echoes=" + count.get());
                            if (echo != null) {
                                rtts.add(new long[]{t1 - t0});
                                count.incrementAndGet();
                            }
                        }
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                }
            });
            workers[w].start();
        }
        for (Thread t : workers) t.join();

        long[] all = rtts.stream().mapToLong(a -> a[0]).sorted().toArray();
        if (all.length == 0) { System.out.println("NO ECHOES"); return; }
        double p50 = all[(int) (all.length * 0.50)] / 1e3;
        double p99 = all[Math.min(all.length - 1, (int) (all.length * 0.99))] / 1e3;
        System.out.printf("echoes=%d throughput=%.0f msg/s rtt_us p50=%.0f p99=%.0f%n",
                all.length, all.length / (double) seconds, p50, p99);
        for (Socket s : sockets) s.close();
    }
}
