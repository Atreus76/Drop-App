package app.drop.restaurant;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import static org.hamcrest.Matchers.hasSize;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@ActiveProfiles("demo")
@Transactional // undoes each test's changes
class MenuApiTest {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:18-alpine");

    private static final String HANH = "/api/restaurants/11111111-1111-1111-1111-111111111111/menu";
    private static final String SON = "/api/restaurants/22222222-2222-2222-2222-222222222222/menu";
    private static final String PHO = HANH + "/items/11111111-0000-0000-0000-000000000001";

    @Autowired
    MockMvc http;

    @Test
    void anyoneCanReadAMenu() throws Exception {
        http.perform(get(HANH))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.restaurant.name").value("Bếp Cô Hạnh"))
                .andExpect(jsonPath("$.items", hasSize(6)))
                .andExpect(jsonPath("$.items[0].price").value(65000));
    }

    @Test
    void unknownRestaurantIsNotFound() throws Exception {
        http.perform(get("/api/restaurants/33333333-3333-3333-3333-333333333333/menu"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RESTAURANT_NOT_FOUND"));
    }

    @Test
    void anOwnerSeesOnlyTheirOwnRestaurant() throws Exception {
        http.perform(get("/api/restaurants/mine").with(user(12, "RESTAURANT")))
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].name").value("Bánh Mì Sơn"));
    }

    @Test
    void anOwnerAddsChangesAndRemovesADish() throws Exception {
        http.perform(post(HANH + "/items").with(user(11, "RESTAURANT")).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name": " Chè ", "price": 20000}"""))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.name").value("Chè"))
                .andExpect(jsonPath("$.available").value(true));

        http.perform(patch(PHO).with(user(11, "RESTAURANT")).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"price": 70000}"""))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.price").value(70000))
                .andExpect(jsonPath("$.name").value("Phở bò tái"));

        http.perform(delete(PHO).with(user(11, "RESTAURANT"))).andExpect(status().isNoContent());
        http.perform(get(HANH)).andExpect(jsonPath("$.items", hasSize(6)));
    }

    @Test
    void nobodyElseCanChangeAMenu() throws Exception {
        var change = """
                {"price": 1}""";
        http.perform(patch(PHO).contentType(MediaType.APPLICATION_JSON).content(change))
                .andExpect(status().isUnauthorized());
        http.perform(patch(PHO).with(user(1, "CUSTOMER")).contentType(MediaType.APPLICATION_JSON).content(change))
                .andExpect(status().isForbidden());
        http.perform(patch(PHO).with(user(12, "RESTAURANT")).contentType(MediaType.APPLICATION_JSON).content(change))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("NOT_YOUR_RESTAURANT"));
        // Their own restaurant in the address, someone else's dish.
        http.perform(delete(SON + "/items/11111111-0000-0000-0000-000000000001").with(user(12, "RESTAURANT")))
                .andExpect(status().isNotFound());
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-1", "0.5", "1.0e20", "100000001", "\"abc\""})
    void badPricesAreRejected(String price) throws Exception {
        http.perform(patch(PHO).with(user(11, "RESTAURANT")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"price\": " + price + "}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "\\u00a0", "\\u2003", "a\\u0000", "\\ud800"})
    void badNamesAreRejected(String name) throws Exception {
        http.perform(patch(PHO).with(user(11, "RESTAURANT")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\": \"" + name + "\"}"))
                .andExpect(status().isBadRequest());
    }

    private static RequestPostProcessor user(int number, String role) {
        return jwt().jwt(j -> j.subject("00000000-0000-0000-0000-%012d".formatted(number)))
                .authorities(new SimpleGrantedAuthority("ROLE_" + role));
    }
}
