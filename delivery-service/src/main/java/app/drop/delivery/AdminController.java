package app.drop.delivery;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
class AdminController {

    private final Drivers drivers;

    AdminController(Drivers drivers) {
        this.drivers = drivers;
    }

    @GetMapping("/api/drivers")
    List<Drivers.AdminView> all() {
        return drivers.all();
    }
}
