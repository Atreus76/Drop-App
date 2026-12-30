package app.drop.restaurant;

import app.drop.messages.DeliveryEvent.OrderPickedUp;
import app.drop.messages.Message;
import app.drop.messages.OrderReply.CookingStarted;
import app.drop.messages.OrderReply.RestaurantAccepted;
import app.drop.messages.OrderReply.RestaurantRejected;
import app.drop.messages.OrderReply.TicketCancelled;
import app.drop.messages.RestaurantCommand;
import app.drop.messages.RestaurantCommand.CancelTicket;
import app.drop.messages.RestaurantCommand.RequestAcceptance;
import app.drop.messages.RestaurantCommand.StartCooking;
import app.drop.messages.RestaurantEvent.FoodReady;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.empty;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("demo")
@Import({Containers.class, SentMessages.class})
class TicketTest {

    private static final UUID RESTAURANT = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final String TICKETS = "/api/restaurants/" + RESTAURANT + "/tickets";

    @Autowired
    MockMvc http;
    @Autowired
    TicketService tickets;
    @Autowired
    SentMessages sent;

    private final UUID order = UUID.randomUUID();

    @Test
    void acceptCookReady() throws Exception {
        command(request());
        http.perform(get(TICKETS).with(owner(11)))
                .andExpect(jsonPath("$[?(@.orderId=='" + order + "')].items[0].name").value("Phở"));
        answer("ready").andExpect(status().isConflict());
        answer("accept").andExpect(status().isNoContent());
        answer("accept").andExpect(status().isNoContent());
        answer("reject").andExpect(status().isConflict());
        answer("ready").andExpect(status().isConflict()); // not charged yet
        command(new StartCooking(order, "Quân"));
        command(new StartCooking(order, "Quân")); // an admin sent it again
        answer("ready").andExpect(status().isNoContent());
        expectSent(new RestaurantAccepted(order), new CookingStarted(order), new CookingStarted(order), new FoodReady(order));
        expectOnBoard("READY");
        http.perform(get(TICKETS).with(owner(11)))
                .andExpect(jsonPath("$[?(@.orderId=='" + order + "')].driverName").value(contains("Quân")));
        tickets.receiveDeliveryEvent(sent.record(new OrderPickedUp(order, Instant.now()), UUID.randomUUID()));
        http.perform(get(TICKETS).with(owner(11))).andExpect(jsonPath("$[?(@.orderId=='" + order + "')]").value(empty()));
        answer("ready").andExpect(status().isNoContent()); // repeated late: still fine
    }

    @Test
    void reject() throws Exception {
        command(request());
        answer("reject").andExpect(status().isNoContent());
        answer("reject").andExpect(status().isNoContent());
        answer("accept").andExpect(status().isConflict());
        expectSent(new RestaurantRejected(order));
    }

    @Test
    void aCancelledTicketLeavesTheBoardAndCannotBeAccepted() throws Exception {
        command(request());
        command(new CancelTicket(order));
        command(new CancelTicket(order)); // an admin sent it again
        http.perform(get(TICKETS).with(owner(11))).andExpect(jsonPath("$[?(@.orderId=='" + order + "')]").value(empty()));
        answer("accept").andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("TICKET_CLOSED"));
        expectSent(new TicketCancelled(order), new TicketCancelled(order));
    }

    @Test
    void aCancelBeforeTheRequestWins() throws Exception {
        command(new CancelTicket(order));
        command(request());
        http.perform(get(TICKETS).with(owner(11))).andExpect(jsonPath("$[?(@.orderId=='" + order + "')]").value(empty()));
        expectSent(new TicketCancelled(order));
    }

    @Test
    void theBoardIsPrivate() throws Exception {
        command(request());
        http.perform(get(TICKETS)).andExpect(status().isUnauthorized());
        http.perform(get(TICKETS).with(owner(12))).andExpect(status().isForbidden());
        http.perform(post(TICKETS + "/" + order + "/accept").with(owner(12))).andExpect(status().isForbidden());
        // Their own restaurant in the address, someone else's order.
        http.perform(post("/api/restaurants/22222222-2222-2222-2222-222222222222/tickets/" + order + "/accept").with(owner(12)))
                .andExpect(status().isNotFound());
        command(new CancelTicket(order));
    }

    private RequestAcceptance request() {
        return new RequestAcceptance(order, 1001, RESTAURANT, List.of(new RequestAcceptance.Item("Phở", 2)), Instant.now());
    }

    private void command(RestaurantCommand command) {
        tickets.receive(sent.record(command, UUID.randomUUID()));
    }

    private ResultActions answer(String answer) throws Exception {
        return http.perform(post(TICKETS + "/" + order + "/" + answer).with(owner(11)));
    }

    private void expectOnBoard(String status) throws Exception {
        http.perform(get(TICKETS).with(owner(11)))
                .andExpect(jsonPath("$[?(@.orderId=='" + order + "')].status").value(contains(status)));
    }

    private void expectSent(Message... messages) {
        await().untilAsserted(() -> assertThat(sent.about(order)).containsExactlyInAnyOrder(messages));
    }

    private static RequestPostProcessor owner(int number) {
        return jwt().jwt(j -> j.subject("00000000-0000-0000-0000-%012d".formatted(number)))
                .authorities(new SimpleGrantedAuthority("ROLE_RESTAURANT"));
    }
}
