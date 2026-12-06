import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/**
 * Closed-loop HTTP load generator.
 * Usage: java LoadGen.java <METHOD> <urlTemplate> <concurrency> <durationSec> [body] [header:value ...]
 * {r} in url/body -> random int 0..RANGE-1 (env RANGE, default 1000), {u} -> unique counter.
 */
public class LoadGen {
  public static void main(String[] a) throws Exception {
    String method = a[0], url = a[1];
    int conc = Integer.parseInt(a[2]);
    int dur = Integer.parseInt(a[3]);
    String body = a.length > 4 && !a[4].isEmpty() ? a[4] : null;
    List<String[]> headers = new ArrayList<>();
    for (int i = 5; i < a.length; i++) { int k = a[i].indexOf(':'); headers.add(new String[]{a[i].substring(0, k), a[i].substring(k + 1)}); }
    int range = Integer.parseInt(System.getenv().getOrDefault("RANGE", "1000"));
    int warm = Integer.parseInt(System.getenv().getOrDefault("WARMUP", "5"));

    HttpClient client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
        .connectTimeout(Duration.ofSeconds(5)).executor(Executors.newFixedThreadPool(conc)).build();
    AtomicLong uniq = new AtomicLong(System.nanoTime() % 1_000_000_000L);
    ConcurrentLinkedQueue<long[]> samples = new ConcurrentLinkedQueue<>();
    ConcurrentHashMap<String, AtomicLong> codes = new ConcurrentHashMap<>();
    long warmEnd = System.nanoTime() + warm * 1_000_000_000L;
    long end = warmEnd + dur * 1_000_000_000L;
    ExecutorService pool = Executors.newFixedThreadPool(conc);
    CountDownLatch done = new CountDownLatch(conc);
    for (int t = 0; t < conc; t++) {
      pool.submit(() -> {
        ThreadLocalRandom rnd = ThreadLocalRandom.current();
        long[] buf = new long[1 << 16]; int n = 0;
        try {
          while (true) {
            long now = System.nanoTime();
            if (now > end) break;
            String r = String.valueOf(rnd.nextInt(range)), u = String.valueOf(uniq.incrementAndGet()), s2 = String.valueOf(rnd.nextInt(range));
            HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url.replace("{r}", r).replace("{s}", s2).replace("{u}", u)))
                .timeout(Duration.ofSeconds(30));
            for (String[] h : headers) b.header(h[0], h[1]);
            if (body != null) b.header("Content-Type", "application/json")
                .method(method, HttpRequest.BodyPublishers.ofString(body.replace("{r}", r).replace("{s}", s2).replace("{u}", u)));
            else b.method(method, HttpRequest.BodyPublishers.noBody());
            String code;
            long s = System.nanoTime();
            try { code = String.valueOf(client.send(b.build(), HttpResponse.BodyHandlers.discarding()).statusCode()); }
            catch (Exception e) { code = e.getClass().getSimpleName(); }
            long lat = System.nanoTime() - s;
            if (s >= warmEnd) {
              codes.computeIfAbsent(code, k -> new AtomicLong()).incrementAndGet();
              if (code.startsWith("2")) { if (n == buf.length) { samples.add(Arrays.copyOf(buf, n)); n = 0; } buf[n++] = lat; }
            }
          }
        } finally { samples.add(Arrays.copyOf(buf, n)); done.countDown(); }
      });
    }
    done.await(); pool.shutdown();
    long total = samples.stream().mapToLong(x -> x.length).sum();
    long[] all = new long[(int) total]; int i = 0;
    for (long[] x : samples) for (long v : x) all[i++] = v;
    Arrays.sort(all);
    long req = codes.values().stream().mapToLong(AtomicLong::get).sum();
    double mean = total == 0 ? 0 : Arrays.stream(all).average().orElse(0) / 1e6;
    System.out.printf("RESULT method=%s conc=%d dur=%ds requests=%d ok=%d rps=%.1f okrps=%.1f errRate=%.2f%% mean=%.2fms p50=%.2fms p90=%.2fms p95=%.2fms p99=%.2fms max=%.2fms codes=%s%n",
        method, conc, dur, req, total, req / (double) dur, total / (double) dur, req == 0 ? 0 : 100.0 * (req - total) / req, mean,
        p(all, 50), p(all, 90), p(all, 95), p(all, 99), total == 0 ? 0 : all[all.length - 1] / 1e6, codes);
    System.exit(0);
  }
  static double p(long[] s, double q) { return s.length == 0 ? 0 : s[Math.min(s.length - 1, (int) Math.ceil(q / 100 * s.length) - 1)] / 1e6; }
}
