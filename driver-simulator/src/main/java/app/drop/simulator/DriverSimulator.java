package app.drop.simulator;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/** Starts the fake drivers, each on its own virtual thread, and reports what they did. */
public class DriverSimulator {

    static final AtomicInteger delivered = new AtomicInteger();
    static final AtomicInteger errors = new AtomicInteger();

    public static void main(String[] args) throws Exception {
        var count = Integer.parseInt(setting("DRIVERS", "100"));
        var tick = Duration.ofMillis(Long.parseLong(setting("TICK_MS", "3000")));
        // 10 times as fast as real traffic, so that a demo does not take half an hour.
        var speed = Double.parseDouble(setting("SPEED_KMH", "300"));
        var api = new Api(setting("GATEWAY_URL", "http://localhost:8080"),
                setting("TOKEN_URL", "http://localhost:8180/realms/drop/protocol/openid-connect/token"),
                setting("CLIENT_SECRET", "driver-simulator"));

        try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 1; i <= count; i++) {
                // The same number is the same driver after a restart, and goes on with its job.
                var id = UUID.nameUUIDFromBytes(("simulated-driver-" + i).getBytes(StandardCharsets.UTF_8));
                threads.submit(new FakeDriver(id, i, api, tick, speed));
            }
            System.out.printf("%d drivers are on the road%n", count);
            while (true) {
                Thread.sleep(Duration.ofMinutes(1));
                System.out.printf("%d orders delivered, %d calls failed%n", delivered.get(), errors.getAndSet(0));
            }
        }
    }

    private static String setting(String name, String normal) {
        var value = System.getenv(name);
        return value == null || value.isBlank() ? normal : value;
    }
}
