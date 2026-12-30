package app.drop.tracking;

import jakarta.servlet.DispatcherType;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;

@Configuration
class SecurityConfig {

    @Bean
    SecurityFilterChain security(HttpSecurity http) throws Exception {
        return http
                // Safe to switch off: login travels in a header or a message, never in a cookie the browser adds by itself.
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(a -> a
                        // An unexpected failure is passed on inside the service. It must stay a 500 and not become "log in".
                        .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                        .requestMatchers("/actuator/health/**").permitAll()
                        // Only other services can reach this: the gateway does not forward /internal.
                        .requestMatchers("/internal/**").permitAll()
                        // LiveHandler asks for the token as the first message.
                        .requestMatchers("/api/tracking/orders/*/live").permitAll()
                        .anyRequest().hasAnyRole("DRIVER", PositionController.SIMULATOR))
                .oauth2ResourceServer(o -> o.jwt(Customizer.withDefaults()))
                .build();
    }
}
