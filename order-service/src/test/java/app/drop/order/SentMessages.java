package app.drop.order;

import app.drop.messages.Message;
import app.drop.messages.Topics;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.KafkaListener;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Plays the other services: collects what this one sends to Kafka, and makes messages for it. */
class SentMessages {

    private final List<Message> all = new CopyOnWriteArrayList<>();
    private final JsonMapper json;

    SentMessages(JsonMapper json) {
        this.json = json;
    }

    @KafkaListener(groupId = "test", topics = {Topics.PAYMENT_COMMANDS, Topics.RESTAURANT_COMMANDS,
            Topics.DELIVERY_COMMANDS, Topics.ORDER_EVENTS})
    void collect(ConsumerRecord<String, String> record) {
        all.add(json.readValue(record.value(), Message.class));
    }

    List<Message> about(UUID orderId) {
        return all.stream().filter(m -> m.orderId().equals(orderId)).toList();
    }

    ConsumerRecord<String, String> record(Message message, UUID id) {
        var record = new ConsumerRecord<>("test", 0, 0, message.orderId().toString(),
                json.writerFor(Message.class).writeValueAsString(message));
        record.headers().add(Topics.MESSAGE_ID, id.toString().getBytes(UTF_8));
        return record;
    }
}
