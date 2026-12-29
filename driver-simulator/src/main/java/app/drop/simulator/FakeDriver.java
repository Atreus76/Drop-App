package app.drop.simulator;

import tools.jackson.databind.JsonNode;

import java.io.IOException;
import java.time.Duration;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

/**
 * One driver: wanders around, answers offers like a person would, and brings the food. It keeps no job in memory;
 * every step looks at what the server says, so it survives a restart of either side.
 */
class FakeDriver implements Runnable {

    private static final String[] NAMES = {"Quân", "Mai", "Tú", "Hà", "Long", "Thảo", "Dũng", "Ngọc", "Việt", "Lan"};
    /** Hoàn Kiếm lake, Hà Nội. */
    private static final double CENTRE_LAT = 21.0285;
    private static final double CENTRE_LNG = 105.8542;
    private static final double KM_PER_DEGREE = 111.2;

    private final UUID id;
    private final String name;
    private final Api api;
    private final Duration tick;
    private final double kmPerTick;
    private final Random random;
    private double lat;
    private double lng;
    private double[] wanderTo;
    private boolean online;
    private String ignored;

    FakeDriver(UUID id, int number, Api api, Duration tick, double speedKmh) {
        this.id = id;
        this.name = NAMES[number % NAMES.length] + " " + number;
        this.api = api;
        this.tick = tick;
        this.kmPerTick = speedKmh * tick.toMillis() / 3_600_000.0;
        this.random = new Random(number);
        var start = somewhere();
        lat = start[0];
        lng = start[1];
    }

    @Override
    public void run() {
        try {
            Thread.sleep(random.nextLong(tick.toMillis())); // or all would call at the same moment
            while (true) {
                try {
                    step();
                } catch (IOException | RuntimeException e) {
                    DriverSimulator.errors.incrementAndGet(); // the server may be starting; the next step tries again
                }
                Thread.sleep(tick);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void step() throws IOException, InterruptedException {
        reportPosition();
        var reply = online
                ? api.call(id, "GET", "/driver", null)
                : api.call(id, "PUT", "/driver/online", Map.of("name", name));
        online = reply.status() == 200;
        if (!online) {
            DriverSimulator.errors.incrementAndGet();
            return;
        }
        var job = reply.body().get("job");
        if (job == null || job.isNull()) {
            wander();
            return;
        }
        var order = job.get("orderId").asString();
        switch (job.get("status").asString()) {
            case "OFFERED" -> answer(order);
            case "ASSIGNED" -> {
                if (moveTo(job.get("pickup")) && job.get("foodReady").asBoolean()) act(order, "pickup");
            }
            case "PICKED_UP" -> {
                if (moveTo(job.get("dropoff")) && act(order, "deliver")) DriverSimulator.delivered.incrementAndGet();
            }
            default -> { }
        }
    }

    /** Without tracking-service nobody sees the driver, but the food still arrives. */
    private void reportPosition() throws InterruptedException {
        try {
            if (api.call(id, "PUT", "/tracking/position", Map.of("lat", lat, "lng", lng)).status() != 204) {
                DriverSimulator.errors.incrementAndGet();
            }
        } catch (IOException e) {
            DriverSimulator.errors.incrementAndGet();
        }
    }

    /** 8 of 10 say yes, one says no, and one does not look at the phone. */
    private void answer(String order) throws IOException, InterruptedException {
        if (order.equals(ignored)) {
            return;
        }
        switch (random.nextInt(10)) {
            case 0 -> act(order, "decline");
            case 1 -> ignored = order;
            default -> act(order, "accept");
        }
    }

    private boolean act(String order, String what) throws IOException, InterruptedException {
        return api.call(id, "POST", "/driver/job/" + order + "/" + what, null).status() == 204;
    }

    private void wander() {
        if (wanderTo == null || moveTo(wanderTo[0], wanderTo[1])) {
            wanderTo = somewhere();
        }
    }

    private boolean moveTo(JsonNode point) {
        return moveTo(point.get("lat").asDouble(), point.get("lng").asDouble());
    }

    /** @return true when the driver has arrived */
    private boolean moveTo(double toLat, double toLng) {
        var north = (toLat - lat) * KM_PER_DEGREE;
        var east = (toLng - lng) * KM_PER_DEGREE * Math.cos(Math.toRadians(lat));
        var km = Math.hypot(north, east);
        var part = km <= kmPerTick ? 1 : kmPerTick / km;
        lat += (toLat - lat) * part;
        lng += (toLng - lng) * part;
        return part == 1;
    }

    private double[] somewhere() {
        return new double[]{CENTRE_LAT + (random.nextDouble() - 0.5) * 0.05, CENTRE_LNG + (random.nextDouble() - 0.5) * 0.05};
    }
}
