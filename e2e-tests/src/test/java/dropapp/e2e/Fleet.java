package dropapp.e2e;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/** Drivers who accept every offer at once. They never cook or deliver, so each takes one order. */
final class Fleet implements AutoCloseable {
    final List<Driver> drivers = new ArrayList<>();
    private final Thread work;
    private volatile boolean open = true;

    Fleet(int size) {
        for (int i = 0; i < size; i++) {
            drivers.add(Driver.named("Fleet " + i).online(1 + i / 100.0));
        }
        work = Thread.ofVirtual().start(this::run);
    }

    private void run() {
        long round = 0;
        while (open) {
            try {
                boolean signOfLife = round++ % 60 == 0;
                var all = Driver.all();
                for (Driver driver : drivers) {
                    var now = all.get(driver.id());
                    switch (now.get("status").asText()) {
                        case "OFFERED" -> driver.job(now.get("orderId").asText(), "accept");
                        case "AVAILABLE" -> {
                            if (signOfLife) {
                                driver.at(1);
                            }
                        }
                        default -> { }
                    }
                }
            } catch (AssertionError e) {
                // a service is down on purpose; try again
            }
            Saga.pause(100);
        }
    }

    @Override
    public void close() {
        open = false;
        try {
            work.join();
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
        Consumer<Driver> leave = Driver::offline; // 409 for those with a job, and they are not offered another one
        drivers.forEach(leave);
    }
}
