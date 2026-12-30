package app.drop.delivery;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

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

    record AdminView(UUID id, String name, Status status, UUID orderId) {
    }

    record Driver(UUID id, String name, Status status, UUID orderId) {
    }

    private final JdbcClient db;

    Drivers(JdbcClient db) {
        this.db = db;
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

    /** Those of the given drivers who are free and were not asked for this order before, in the same sequence. */
    List<UUID> free(UUID orderId, List<UUID> nearest, int limit) {
        return db.sql("""
                        SELECT id FROM driver d
                        WHERE id = ANY(:nearest) AND status = 'AVAILABLE'
                          AND NOT EXISTS (SELECT 1 FROM offer o WHERE o.order_id = :orderId AND o.driver_id = d.id)
                        ORDER BY array_position(:nearest, id)
                        LIMIT :limit""")
                .param("nearest", nearest.toArray(UUID[]::new)).param("orderId", orderId).param("limit", limit)
                .query(UUID.class).list();
    }

    boolean isAnyoneFree(UUID orderId, List<UUID> nearest) {
        return !free(orderId, nearest, 1).isEmpty();
    }

    void rememberOffer(UUID orderId, UUID driverId) {
        db.sql("INSERT INTO offer (order_id, driver_id) VALUES (?, ?)").params(orderId, driverId).update();
    }

    /** A driver who has a job keeps it: coming online again after a crash of the phone must not lose the food. */
    void online(UUID id, String name) {
        db.sql("""
                        INSERT INTO driver (id, name, status) VALUES (:id, :name, 'AVAILABLE')
                        ON CONFLICT (id) DO UPDATE SET name = :name,
                            status = CASE driver.status WHEN 'OFFLINE' THEN 'AVAILABLE' ELSE driver.status END""")
                .param("id", id).param("name", name).update();
    }

    boolean offline(UUID id) {
        return db.sql("UPDATE driver SET status = 'OFFLINE' WHERE id = ? AND status IN ('AVAILABLE', 'OFFLINE')")
                .param(id).update() == 1;
    }

    List<AdminView> all() {
        return db.sql("SELECT id, name, status, order_id FROM driver ORDER BY name, id")
                .query(AdminView.class).list();
    }

    /** Empty when this driver was never online. */
    Optional<Driver> find(UUID id) {
        return db.sql("SELECT id, name, status, order_id FROM driver WHERE id = ?").param(id).query(Driver.class).optional();
    }
}
