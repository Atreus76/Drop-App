package app.drop.order;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** Lets the basket show the right total before the customer logs in. */
@RestController
class DeliveryFeeController {

    private final DropProperties properties;

    DeliveryFeeController(DropProperties properties) {
        this.properties = properties;
    }

    @GetMapping("/api/delivery-fee")
    DeliveryFee fee() {
        return new DeliveryFee(properties.deliveryFee());
    }

    record DeliveryFee(long deliveryFee) {
    }
}
