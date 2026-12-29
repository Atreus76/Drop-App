package app.drop.delivery;

import app.drop.messages.Location;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.UUID;

@RestController
@RequestMapping("/api/driver")
class DriverController {

    static final String SIMULATOR = "DRIVER_SIMULATOR";

    private final Drivers drivers;
    private final DeliveryRepository deliveries;
    private final DeliveryService service;

    DriverController(Drivers drivers, DeliveryRepository deliveries, DeliveryService service) {
        this.drivers = drivers;
        this.deliveries = deliveries;
        this.service = service;
    }

    /** A driver acts as themselves. Only the simulator may say which driver it is playing. */
    @ModelAttribute("driverId")
    UUID driverId(@AuthenticationPrincipal Jwt user, @RequestHeader(name = "X-Driver-Id", required = false) UUID played) {
        if (!user.getClaimAsStringList("roles").contains(SIMULATOR)) {
            return UUID.fromString(user.getSubject());
        }
        if (played == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "The simulator must send X-Driver-Id.");
        }
        return played;
    }

    @PutMapping("/online")
    DriverView online(@ModelAttribute("driverId") UUID id, @Valid @RequestBody Online request) {
        drivers.online(id, request.name().strip(), request.location().toLocation());
        return view(drivers.find(id).orElseThrow());
    }

    @PostMapping("/offline")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void offline(@ModelAttribute("driverId") UUID id) {
        if (!drivers.offline(id)) {
            throw new ApiException(HttpStatus.CONFLICT, "HAS_JOB", "Decline or finish your job first.");
        }
    }

    /** Also the sign of life, and the way to hear about a job: one call every 3 seconds does all three. */
    @PutMapping("/location")
    DriverView location(@ModelAttribute("driverId") UUID id, @Valid @RequestBody Point point) {
        return view(drivers.move(id, point.toLocation()).orElseThrow(() ->
                new ApiException(HttpStatus.CONFLICT, "NOT_ONLINE", "Go online first.")));
    }

    @PostMapping("/job/{orderId}/accept")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void accept(@ModelAttribute("driverId") UUID id, @PathVariable UUID orderId) {
        service.accept(id, orderId);
    }

    @PostMapping("/job/{orderId}/decline")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void decline(@ModelAttribute("driverId") UUID id, @PathVariable UUID orderId) {
        service.decline(id, orderId);
    }

    @PostMapping("/job/{orderId}/pickup")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void pickUp(@ModelAttribute("driverId") UUID id, @PathVariable UUID orderId) {
        service.pickUp(id, orderId);
    }

    @PostMapping("/job/{orderId}/deliver")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void deliver(@ModelAttribute("driverId") UUID id, @PathVariable UUID orderId) {
        service.deliver(id, orderId);
    }

    private DriverView view(Drivers.Driver driver) {
        var job = driver.orderId() == null ? null : deliveries.findById(driver.orderId())
                .filter(d -> driver.id().equals(d.driverId())).map(Job::of).orElse(null);
        return new DriverView(driver.status(), job);
    }

    record Point(@NotNull @DecimalMin("-90") @DecimalMax("90") Double lat,
                 @NotNull @DecimalMin("-180") @DecimalMax("180") Double lng) {
        Location toLocation() {
            return new Location(lat, lng);
        }
    }

    record Online(@NotNull @Size(max = 120) @Pattern(regexp = "[^\\p{Cntrl}\\p{Cs}]*[^\\s\\p{Z}\\p{Cntrl}\\p{Cs}][^\\p{Cntrl}\\p{Cs}]*",
                          message = "must have a visible character") String name,
                  @NotNull @Valid Point location) {
    }

    record DriverView(Drivers.Status status, Job job) {
    }

    record Job(UUID orderId, long orderNumber, Delivery.Status status, String restaurantName, Location pickup,
               Location dropoff, String deliveryAddress, String driverNote, boolean foodReady, Instant offerExpiresAt) {
        static Job of(Delivery d) {
            return new Job(d.orderId(), d.orderNumber(), d.status(), d.restaurantName(), d.pickup(), d.dropoff(),
                    d.deliveryAddress(), d.driverNote(), d.foodReady(), d.dueAt());
        }
    }
}
