package app.drop.gateway;

import jakarta.servlet.DispatcherType;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;

/**
 * The gateway turns away callers without a valid token. Who may do what is decided again, in detail,
 * by each service, so a service stays safe if something reaches it without passing through here.
 */
@Configuration
class SecurityConfig {

    @Bean
    SecurityFilterChain security(HttpSecurity http) throws Exception {
        return http
                // Safe to switch off: login travels in a header, never in a cookie the browser adds by itself.
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(a -> a
                        // An unexpected failure is passed on inside the service. It must stay a 500 and not become "log in".
                        .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                        .requestMatchers("/api/restaurants/mine", "/api/restaurants/*/tickets/**").authenticated()
                        .requestMatchers(HttpMethod.GET, "/api/restaurants/**", "/api/delivery-fee",
                                "/api/search", "/api/reviews", "/api/ratings").permitAll()
                        // A browser can't send a header with a WebSocket. tracking-service asks for the token as the first message.
                        .requestMatchers("/api/tracking/orders/*/live").permitAll()
                        .requestMatchers("/api/**").authenticated()
                        .anyRequest().permitAll())
                .oauth2ResourceServer(o -> o.jwt(Customizer.withDefaults()))
                .build();
    }
}
