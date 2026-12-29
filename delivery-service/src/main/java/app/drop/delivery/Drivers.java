package app.drop.delivery;

import app.drop.messages.Location;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * The drivers. Plain SQL on purpose: every change of status is one statement that also checks the old status, so two
 * things that happen at once can never both win.
 */
@Repository
class Drivers {

    enum Status {
        OFFLINE, AVAILABLE, OFFERED, BUSY
    }

    record AdminView(UUID id, String name, Status status, UUID orderId, Instant lastSeenAt) {
    }

    record Driver(UUID id, String name, Status status, UUID orderId) {
    }

    private final JdbcClient db;
    private final Duration silence;

    Drivers(JdbcClient db, @Value("${drop.driver-silence}") Duration silence) {
        this.db = db;
        this.silence = silence;
    }

    /** One driver, one job: of all the orders that want this driver, one changes a row and the others change none. */
    boolean claim(UUID driverId, UUID orderId) {
        return db.sql("UPDATE driver SET status = 'OFFERED', order_id = ? WHERE id = ? AND status = 'AVAILABLE'")
                .params(orderId, driverId).update() == 1;
    }

    boolean startJob(UUID driverId, UUID orderId) {
        return db.sql("UPDATE driver SET status = 'BUSY' WHERE id = ? AND order_id = ? AND status = 'OFFERED'")
                .params(driverId, orderId).update() == 1;
    }

    /** Frees whoever has this order. Does nothing when nobody has it. */
    void free(UUID orderId) {
        db.sql("UPDATE driver SET status = 'AVAILABLE', order_id = NULL WHERE order_id = ?").param(orderId).update();
    }

    /** The nearest drivers who are free, gave a sign of life, and were not asked for this order before. */
    List<UUID> nearest(UUID orderId, Location to, int limit) {
        // On the scale of a city the earth is flat, but a degree of longitude is shorter than one of latitude.
        return db.sql("""
                        SELECT id FROM driver d
                        WHERE status = 'AVAILABLE' AND seen_at > :aliveSince
                          AND NOT EXISTS (SELECT 1 FROM offer o WHERE o.order_id = :orderId AND o.driver_id = d.id)
                        ORDER BY (lat - :lat) ^ 2 + ((lng - :lng) * cos(radians(:lat))) ^ 2, id
                        LIMIT :limit""")
                .param("aliveSince", Instant.now().minus(silence).atOffset(ZoneOffset.UTC))
                .param("orderId", orderId).param("lat", to.lat()).param("lng", to.lng()).param("limit", limit)
                .query(UUID.class).list();
    }

    void rememberOffer(UUID orderId, UUID driverId) {
        db.sql("INSERT INTO offer (order_id, driver_id) VALUES (?, ?)").params(orderId, driverId).update();
    }

    /** A driver who has a job keeps it: coming online again after a crash of the phone must not lose the food. */
    void online(UUID id, String name, Location at) {
        db.sql("""
                        INSERT INTO driver (id, name, status, lat, lng, seen_at) VALUES (:id, :name, 'AVAILABLE', :lat, :lng, now())
                        ON CONFLICT (id) DO UPDATE SET name = :name, lat = :lat, lng = :lng, seen_at = now(),
                            status = CASE driver.status WHEN 'OFFLINE' THEN 'AVAILABLE' ELSE driver.status END""")
                .param("id", id).param("name", name).param("lat", at.lat()).param("lng", at.lng()).update();
    }

    boolean offline(UUID id) {
        return db.sql("UPDATE driver SET status = 'OFFLINE' WHERE id = ? AND status IN ('AVAILABLE', 'OFFLINE')")
                .param(id).update() == 1;
    }

    /** Empty when this driver was never online. */
    Optional<Driver> move(UUID id, Location to) {
        return db.sql("UPDATE driver SET lat = ?, lng = ?, seen_at = now() WHERE id = ? RETURNING id, name, status, order_id")
                .params(to.lat(), to.lng(), id).query(Driver.class).optional();
    }

    List<AdminView> all() {
        return db.sql("SELECT id, name, status, order_id, seen_at AS last_seen_at FROM driver ORDER BY name, id")
                .query(AdminView.class).list();
    }

    Optional<Driver> find(UUID id) {
        return db.sql("SELECT id, name, status, order_id FROM driver WHERE id = ?").param(id).query(Driver.class).optional();
    }
}
