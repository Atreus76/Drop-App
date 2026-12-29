package app.drop.gateway;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class GatewayTest {

    private static HttpServer restaurantService;

    @Autowired
    MockMvc http;

    @BeforeAll
    static void start() throws IOException {
        restaurantService = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        restaurantService.createContext("/", exchange -> {
            var body = exchange.getRequestURI().getPath().getBytes();
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        restaurantService.start();
    }

    @AfterAll
    static void stop() {
        restaurantService.stop(0);
    }

    @DynamicPropertySource
    static void addresses(DynamicPropertyRegistry registry) {
        registry.add("RESTAURANT_SERVICE_URL", () -> "http://127.0.0.1:" + restaurantService.getAddress().getPort());
        registry.add("PAYMENT_SERVICE_URL", () -> "http://127.0.0.1:1");
        registry.add("ORDER_SERVICE_URL", () -> "http://127.0.0.1:1"); // nothing listens here
    }

    @Test
    void menusNeedNoLogin() throws Exception {
        http.perform(get("/api/restaurants/1/menu"))
                .andExpect(status().isOk())
                .andExpect(content().string("/api/restaurants/1/menu"));
    }

    @Test
    void theRestNeedsALogin() throws Exception {
        http.perform(get("/api/me")).andExpect(status().isUnauthorized());
        http.perform(get("/api/orders")).andExpect(status().isUnauthorized());
        http.perform(get("/api/drivers")).andExpect(status().isUnauthorized());
        http.perform(put("/api/tracking/position")).andExpect(status().isUnauthorized());
        http.perform(get("/api/restaurants/mine")).andExpect(status().isUnauthorized());
        http.perform(post("/api/restaurants/1/menu/items")).andExpect(status().isUnauthorized());
    }

    @Test
    void aServiceThatIsDownGivesAClearError() throws Exception {
        http.perform(get("/api/orders").with(jwt()))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("SERVICE_UNAVAILABLE"));
    }

    @Test
    void servesTheWebPages() throws Exception {
        http.perform(get("/index.html")).andExpect(status().isOk());
    }

    @Test
    void internalAddressesAreNotForwarded() throws Exception {
        http.perform(get("/internal/nearest-drivers?lat=21&lng=105").with(jwt())).andExpect(status().isNotFound());
    }
}
