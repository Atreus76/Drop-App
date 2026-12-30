package app.drop.notification;

import app.drop.messages.Message;
import app.drop.messages.Topics;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import java.util.UUID;
import java.util.function.Consumer;

import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * Makes sure that each message does its work once, although Kafka may deliver it more than once.
 * The message ID is saved in the same transaction as the work, so a crash undoes both and the message is tried again.
 */
@Component
class Inbox {

    private final JdbcClient db;
    private final JsonMapper json;

    Inbox(JdbcClient db, JsonMapper json) {
        this.db = db;
        this.json = json;
    }

    @Transactional
    public <T extends Message> void once(ConsumerRecord<String, String> record, Class<T> type, Consumer<T> work) {
        var header = record.headers().lastHeader(Topics.MESSAGE_ID);
        if (header == null) {
            throw new IllegalArgumentException("A message without the header " + Topics.MESSAGE_ID);
        }
        var id = UUID.fromString(new String(header.value(), UTF_8));
        var isNew = db.sql("INSERT INTO inbox (message_id) VALUES (?) ON CONFLICT DO NOTHING").param(id).update() == 1;
        if (isNew) {
            work.accept(json.readerFor(type).readValue(record.value()));
        }
    }

    /** Kafka keeps messages for 7 days, so an older ID can never come back. */
    @Scheduled(cron = "0 0 4 * * *")
    @Transactional
    public void forgetOldMessages() {
        db.sql("DELETE FROM inbox WHERE received_at < now() - interval '30 days'").update();
    }
}
