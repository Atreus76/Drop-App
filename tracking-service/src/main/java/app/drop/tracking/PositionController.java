package app.drop.tracking;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

@RestController
class PositionController {

    static final String SIMULATOR = "DRIVER_SIMULATOR";

    private final Positions positions;
    private final Deliveries deliveries;
    private final LiveChannel live;

    PositionController(Positions positions, Deliveries deliveries, LiveChannel live) {
        this.positions = positions;
        this.deliveries = deliveries;
        this.live = live;
    }

    /** Every 3 seconds from every driver. Nothing is stored for long: a lost position is replaced by the next one. */
    @PutMapping("/api/tracking/position")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void report(@AuthenticationPrincipal Jwt user, @RequestHeader(name = "X-Driver-Id", required = false) UUID played,
                @Valid @RequestBody Point point) {
        var driver = driverId(user, played);
        var position = new Position(point.lat(), point.lng(), Instant.now().truncatedTo(ChronoUnit.MILLIS));
        positions.save(driver, position);
        for (var order : deliveries.ordersOf(driver)) {
            live.publish(new LiveUpdate(order, position));
        }
    }

    /** For delivery-service only: the gateway does not forward this. */
    @GetMapping("/internal/nearest-drivers")
    List<UUID> nearest(@RequestParam double lat, @RequestParam double lng, @RequestParam(defaultValue = "100") int limit) {
        return positions.nearest(lat, lng, limit);
    }

    /** A driver acts as themselves. Only the simulator may say which driver it is playing. */
    private static UUID driverId(Jwt user, UUID played) {
        if (!user.getClaimAsStringList("roles").contains(SIMULATOR)) {
            return UUID.fromString(user.getSubject());
        }
        if (played == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "The simulator must send X-Driver-Id.");
        }
        return played;
    }

    /** Redis has no positions closer to the poles than 85.05 degrees. */
    record Point(@NotNull @DecimalMin("-85") @DecimalMax("85") Double lat,
                 @NotNull @DecimalMin("-180") @DecimalMax("180") Double lng) {
    }
}
