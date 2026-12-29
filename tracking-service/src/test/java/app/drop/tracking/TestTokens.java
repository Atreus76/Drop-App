package app.drop.tracking;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;

import java.time.Instant;
import java.util.List;

/** Stands in for Keycloak. A token is "user ID.role.seconds that it is valid". */
@TestConfiguration(proxyBeanMethods = false)
class TestTokens {

    @Bean
    @Primary
    JwtDecoder decoder() {
        return token -> {
            var parts = token.split("\\.");
            if (parts.length != 3) {
                throw new BadJwtException("not a token");
            }
            return Jwt.withTokenValue(token).header("alg", "none").subject(parts[0]).claim("roles", List.of(parts[1]))
                    .issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(Long.parseLong(parts[2]))).build();
        };
    }
}
