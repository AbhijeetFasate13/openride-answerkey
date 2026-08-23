package spike;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Guide 030 task 7 load rig: opens N WS connections and pumps location frames.
 * Usage: LoadRig <wsUrl> <connections> <msgPerSecPerConn> <durationSec>
 */
public final class LoadRig {

  record Conn(WebSocket ws, String driverId) {}

  public static void main(String[] args) throws Exception {
    String url = args[0];
    int conns = Integer.parseInt(args[1]);
    int ratePerConn = Integer.parseInt(args[2]);
    int seconds = Integer.parseInt(args[3]);

    HttpClient client = HttpClient.newHttpClient();
    AtomicLong sent = new AtomicLong();
    AtomicLong acks = new AtomicLong();
    List<Conn> connsList = new ArrayList<>(conns);
    CountDownLatch connected = new CountDownLatch(conns);

    long t0 = System.currentTimeMillis();
    int launched = 0;
    while (connsList.size() < conns && System.currentTimeMillis() - t0 < 300_000L) {
      // top up in waves until we hold N successful connections
      int need = conns - connsList.size();
      CountDownLatch wave = new CountDownLatch(Math.min(need, 500));
      for (int i = 0; i < Math.min(need, 500); i++) {
        launched++;
        final String driverId = UUID.randomUUID().toString();
        client.newWebSocketBuilder()
            .header("X-Driver-Id", driverId)
            .buildAsync(URI.create(url), new WebSocket.Listener() {
              @Override
              public void onOpen(WebSocket ws) { ws.request(1); }

              @Override
              public CompletionStage<?> onText(WebSocket ws, CharSequence data, boolean last) {
                if (data.toString().contains("ack")) acks.incrementAndGet();
                ws.request(1);
                return null;
              }
            })
            .orTimeout(60, TimeUnit.SECONDS)
            .whenComplete((ws, err) -> {
              if (err == null) {
                synchronized (connsList) { connsList.add(new Conn(ws, driverId)); }
              }
              wave.countDown();
            });
        if (launched % 100 == 0) Thread.sleep(100);
      }
      wave.await(90, TimeUnit.SECONDS);
      Thread.sleep(200);
    }
    long connectMs = System.currentTimeMillis() - t0;
    if (connsList.size() < conns) {
      System.out.println("CONNECT_SHORTFALL have=" + connsList.size()
          + " want=" + conns + " launched=" + launched);
      System.exit(2);
    }

    ScheduledExecutorService pumper = Executors.newScheduledThreadPool(
        Math.min(conns, 256), Thread.ofVirtual().factory());
    long periodMs = ratePerConn > 0 ? Math.max(1, 1000L / ratePerConn) : 1;
    for (Conn c : connsList) {
      pumper.scheduleAtFixedRate(() -> {
        try {
          c.ws().sendText("{\"d\":\"" + c.driverId() + "\",\"lat\":12.9701,\"lng\":77.5901,\"ts\":"
              + System.currentTimeMillis() + "}", true);
          sent.incrementAndGet();
        } catch (Exception ignored) {
        }
      }, 0, periodMs, TimeUnit.MILLISECONDS);
    }

    System.out.println("connected=" + connsList.size() + " in " + connectMs
        + "ms; pumping ~" + conns * ratePerConn + " msg/s for " + seconds + "s");
    Thread.sleep(seconds * 1000L);
    pumper.shutdownNow();

    System.out.println("RESULT sent=" + sent.get() + " acks=" + acks.get()
        + " target=" + (conns * ratePerConn * seconds));
    for (Conn c : connsList) c.ws().abort();
    System.exit(0);
  }
}
