package app.drop.order;

import com.jayway.jsonpath.JsonPath;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Real PostgreSQL, and a small HTTP server that plays restaurant-service. */
@SpringBootTest(properties = {
        "drop.restaurant-service.read-timeout=300ms",
        "resilience4j.circuitbreaker.instances.restaurant-service.wait-duration-in-open-state=200ms"})
@AutoConfigureMockMvc
@Testcontainers
class OrderApiTest {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:18-alpine");

    private static final String RESTAURANT = "11111111-1111-1111-1111-111111111111";
    private static final String PHO = "11111111-0000-0000-0000-000000000001";
    private static final String TEA = "11111111-0000-0000-0000-000000000002";

    private static HttpServer restaurantService;
    private static final AtomicInteger calls = new AtomicInteger();
    private static volatile long phoPrice;
    private static volatile int answer;
    private static volatile long delay;

    @Autowired
    MockMvc http;
    @Autowired
    OrderRepository orders;

    private UUID customer;

    @BeforeAll
    static void startRestaurantService() throws IOException {
        restaurantService = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        restaurantService.createContext("/", exchange -> {
            calls.incrementAndGet();
            try {
                Thread.sleep(delay);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            var status = exchange.getRequestURI().getPath().equals("/api/restaurants/" + RESTAURANT + "/menu") ? answer : 404;
            var body = """
                    {"restaurant": {"id": "%s", "name": "Bếp Cô Hạnh", "description": ""}, "items": [
                      {"id": "%s", "name": "Phở bò tái", "description": "", "price": %d, "available": true},
                      {"id": "%s", "name": "Trà đá", "description": "", "price": 5000, "available": false}]}
                    """.formatted(RESTAURANT, PHO, phoPrice, TEA).getBytes(UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        restaurantService.start();
    }

    @AfterAll
    static void stopRestaurantService() {
        restaurantService.stop(0);
    }

    @DynamicPropertySource
    static void address(DynamicPropertyRegistry registry) {
        registry.add("drop.restaurant-service.url", () -> "http://127.0.0.1:" + restaurantService.getAddress().getPort());
    }

    @BeforeEach
    void allIsWell() {
        customer = UUID.randomUUID();
        phoPrice = 65_000;
        answer = 200;
        delay = 0;
    }

    @Test
    void laterMenuChangesDoNotAlterAnOrder() throws Exception {
        var placed = place(basket(PHO, "2"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("PENDING_PAYMENT"))
                .andExpect(jsonPath("$.restaurantName").value("Bếp Cô Hạnh"))
                .andExpect(jsonPath("$.foodTotal").value(130_000))
                .andExpect(jsonPath("$.total").value(145_000))
                .andReturn().getResponse().getContentAsString(UTF_8);

        phoPrice = 99_000;

        var read = http.perform(get("/api/orders/" + JsonPath.read(placed, "$.id")).with(customer(customer)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(UTF_8);
        assertThat(read).isEqualTo(placed);
    }

    @Test
    void theSameDishTwiceBecomesOneLine() throws Exception {
        place("""
                {"restaurantId": "%s", "deliveryAddress": "24 Hàng Bài", "items": [
                  {"menuItemId": "%s", "quantity": 1}, {"menuItemId": "%s", "quantity": 2}]}""".formatted(RESTAURANT, PHO, PHO))
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].quantity").value(3));
    }

    @Test
    void theSameKeyGivesTheSameOrder() throws Exception {
        var key = UUID.randomUUID();
        var answers = new HashSet<String>();
        try (var threads = Executors.newFixedThreadPool(5)) {
            var tries = new ArrayList<Future<String>>();
            for (int i = 0; i < 5; i++) {
                tries.add(threads.submit(() -> http.perform(post("/api/orders").with(customer(customer))
                                .header("Idempotency-Key", key)
                                .contentType(MediaType.APPLICATION_JSON).content(basket(PHO, "1")))
                        .andExpect(status().isCreated())
                        .andReturn().getResponse().getContentAsString(UTF_8)));
            }
            for (var t : tries) {
                answers.add(t.get());
            }
        }
        assertThat(answers).hasSize(1);
        assertThat(orders.findTop50ByCustomerIdOrderByPlacedAtDesc(customer)).hasSize(1);
    }

    @Test
    void theSameKeyWithAnotherAddressIsRefused() throws Exception {
        var key = UUID.randomUUID();
        var request = post("/api/orders").with(customer(customer)).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON);
        String id = JsonPath.read(http.perform(request.content(basket(PHO, "1")))
                .andReturn().getResponse().getContentAsString(), "$.id");
        http.perform(request.content(basket(PHO, "1").replace("24", "42")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ORDER_ALREADY_PLACED"))
                .andExpect(jsonPath("$.orderId").value(id));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "\\u00a0", "\\u2003", "a\\u0000", "\\ud800"})
    void badAddressesAreRejected(String address) throws Exception {
        place(basket(PHO, "1").replace("24 Hàng Bài", address)).andExpect(status().isBadRequest());
    }

    @Test
    void anotherCustomersOrderIsNotFound() throws Exception {
        String id = JsonPath.read(place(basket(PHO, "1")).andReturn().getResponse().getContentAsString(), "$.id");
        http.perform(get("/api/orders/" + id).with(customer(UUID.randomUUID())))
                .andExpect(status().isNotFound());
    }

    @Test
    void aDishThatIsOffSaleOrUnknownCannotBeOrdered() throws Exception {
        place(basket(TEA, "1")).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ITEM_UNAVAILABLE"));
        place(basket(UUID.randomUUID().toString(), "1")).andExpect(status().is(422))
                .andExpect(jsonPath("$.code").value("ITEM_NOT_ON_MENU"));
        nothingWasSaved();
    }

    @Test
    void theCustomerIsToldWhenThePriceChanged() throws Exception {
        place(basket(PHO, "1").replaceFirst("\\{", "{\"expectedTotal\": 70000, "))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PRICE_CHANGED"));
        nothingWasSaved();
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-1", "1.5", "100", "2147483647", "null"})
    void badQuantitiesAreRejected(String quantity) throws Exception {
        place(basket(PHO, quantity)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        nothingWasSaved();
    }

    @Test
    void onlyCustomersOrder() throws Exception {
        http.perform(post("/api/orders").contentType(MediaType.APPLICATION_JSON).content(basket(PHO, "1"))
                        .with(jwt().authorities(new SimpleGrantedAuthority("ROLE_RESTAURANT"))))
                .andExpect(status().isForbidden());
    }

    @Test
    void aSlowOrBrokenRestaurantServiceGivesAClearErrorAndThenRecovers() throws Exception {
        delay = 1_000;
        unavailable();
        delay = 0;
        answer = 500;
        // Enough failures to open the circuit breaker, whatever ran before this test.
        for (int i = 0; i < 10; i++) {
            unavailable();
        }
        var before = calls.get();
        unavailable();
        assertThat(calls.get()).as("an open circuit does not call").isEqualTo(before);
        nothingWasSaved();

        answer = 200;
        Thread.sleep(400);
        place(basket(PHO, "1")).andExpect(status().isCreated());
        place(basket(PHO, "1")).andExpect(status().isCreated());
    }

    private void unavailable() throws Exception {
        place(basket(PHO, "1")).andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("RESTAURANT_SERVICE_UNAVAILABLE"));
    }

    private void nothingWasSaved() {
        assertThat(orders.findTop50ByCustomerIdOrderByPlacedAtDesc(customer)).isEmpty();
    }

    private ResultActions place(String body) throws Exception {
        return http.perform(post("/api/orders").with(customer(customer))
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private static String basket(String item, String quantity) {
        return """
                {"restaurantId": "%s", "deliveryAddress": "24 Hàng Bài", "items": [{"menuItemId": "%s", "quantity": %s}]}"""
                .formatted(RESTAURANT, item, quantity);
    }

    private static RequestPostProcessor customer(UUID id) {
        return jwt().jwt(j -> j.subject(id.toString())).authorities(new SimpleGrantedAuthority("ROLE_CUSTOMER"));
    }
}
