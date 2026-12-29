package app.drop.order;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** Shows that a login works all the way through: browser, Keycloak, gateway, service. */
@RestController
class MeController {

    @GetMapping("/api/me")
    Me me(@AuthenticationPrincipal Jwt user) {
        var roles = user.getClaimAsStringList("roles");
        return new Me(user.getSubject(), user.getClaimAsString("preferred_username"), user.getClaimAsString("name"),
                // Keycloak adds roles of its own; show only ours.
                roles == null ? List.of() : roles.stream().filter(APP_ROLES::contains).sorted().toList());
    }

    private static final List<String> APP_ROLES = List.of("CUSTOMER", "RESTAURANT", "DRIVER", "ADMIN");

    record Me(String id, String username, String name, List<String> roles) {
    }
}
