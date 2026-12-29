package app.drop.order;

import app.drop.messages.Location;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static app.drop.order.OrderStatus.CANCELLED;
import static app.drop.order.OrderStatus.CANCELLING;
import static app.drop.order.OrderStatus.CHARGING;
import static app.drop.order.OrderStatus.CONFIRMED;
import static app.drop.order.OrderStatus.DELIVERED;
import static app.drop.order.OrderStatus.FINDING_DRIVER;
import static app.drop.order.OrderStatus.PENDING_PAYMENT;
import static app.drop.order.OrderStatus.WAITING_RESTAURANT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OrderStatusTest {

    @Test
    void anOrderThatGoesWell() {
        var order = order();
        for (var next : List.of(WAITING_RESTAURANT, FINDING_DRIVER, CHARGING, CONFIRMED, DELIVERED)) {
            order.moveTo(next);
        }
        assertThat(order.status()).isEqualTo(DELIVERED);
    }

    @ParameterizedTest
    @EnumSource(names = {"PENDING_PAYMENT", "WAITING_RESTAURANT", "FINDING_DRIVER"})
    void canBeCancelledUntilTheCardIsCharged(OrderStatus status) {
        assertThat(status.canBecome(CANCELLING)).isTrue();
        assertThat(status.customerCanCancel()).isTrue();
        assertThat(status.canBecome(CANCELLED)).as("the undo steps cannot be skipped").isFalse();
    }

    @Test
    void cannotBeCancelledAfterTheCharge() {
        assertThat(CONFIRMED.next()).containsExactly(DELIVERED);
        assertThat(CHARGING.customerCanCancel()).isFalse();
    }

    @ParameterizedTest
    @EnumSource(names = {"DELIVERED", "CANCELLED"})
    void theEndIsTheEnd(OrderStatus status) {
        assertThat(status.next()).isEmpty();
    }

    @Test
    void stepsCannotBeSkipped() {
        var order = order();
        assertThatThrownBy(() -> order.moveTo(CONFIRMED)).isInstanceOf(IllegalStateException.class);
        assertThat(order.status()).isEqualTo(PENDING_PAYMENT);
    }

    private static Order order() {
        return new Order(UUID.randomUUID(), UUID.randomUUID(), "Bếp Cô Hạnh", new Location(21.0245, 105.857),
                List.of(new OrderLine(UUID.randomUUID(), "Phở", 65_000, 2)), 15_000, "24 Hàng Bài", null, null, Duration.ofMinutes(15));
    }
}
