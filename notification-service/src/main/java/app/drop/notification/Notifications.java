package app.drop.notification;

import app.drop.messages.OrderEvent;
import app.drop.messages.Topics;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

/**
 * The list of mails to send. Kafka only fills it, so a slow mail server never holds up the reading of events,
 * and what waits here survives a restart.
 */
@Service
@Transactional
class Notifications {

    private static final Logger log = LoggerFactory.getLogger(Notifications.class);
    /** If this process dies while it sends, another try starts after this time. Longer than any try takes. */
    private static final Duration LEASE = Duration.ofMinutes(2);
    private static final Duration LONGEST_WAIT = Duration.ofMinutes(1);
    private static final int TRIES_IF_REFUSED = 5;

    record Mail(long id, UUID orderId, UUID customerId, String kind, String subject, String body, int tries, Instant createdAt,
                String trace) {
    }

    record Entry(String kind, String subject, String status, int tries, Instant createdAt, Instant sentAt, String problem) {
    }

    private final JdbcClient db;
    private final Inbox inbox;
    private final Letters letters;
    private final Traces traces;
    private final NotificationProperties properties;

    Notifications(JdbcClient db, Inbox inbox, Letters letters, Traces traces, NotificationProperties properties) {
        this.db = db;
        this.inbox = inbox;
        this.letters = letters;
        this.traces = traces;
        this.properties = properties;
    }

    @KafkaListener(topics = Topics.ORDER_EVENTS)
    public void receive(ConsumerRecord<String, String> record) {
        inbox.once(record, OrderEvent.class, event -> {
            if (event.details() == null) {
                return; // from before this service existed
            }
            var letter = letters.about(event);
            db.sql("INSERT INTO notification (order_id, customer_id, kind, subject, body, trace) VALUES (?, ?, ?, ?, ?, ?)")
                    .params(event.orderId(), event.customerId(), letter.kind(), letter.subject(), letter.body(), traces.current()).update();
        });
    }

    /**
     * Takes mails that are due, and keeps other workers away from them for a while. A mail waits until the earlier ones
     * about the same order are done, so nobody reads "delivered" before "on its way".
     */
    public List<Mail> takeDue(int limit) {
        return db.sql("""
                        UPDATE notification SET tries = tries + 1, next_try = now() + make_interval(secs => ?)
                        WHERE id IN (SELECT id FROM notification n
                                     WHERE status = 'WAITING' AND next_try <= now()
                                       AND NOT EXISTS (SELECT 1 FROM notification earlier WHERE earlier.order_id = n.order_id
                                                       AND earlier.id < n.id AND earlier.status = 'WAITING')
                                     ORDER BY next_try, id LIMIT ? FOR UPDATE SKIP LOCKED)
                        RETURNING id, order_id, customer_id, kind, subject, body, tries, created_at, trace""")
                .params(LEASE.toSeconds(), limit).query(Mail.class).list();
    }

    public void sent(Mail mail) {
        db.sql("UPDATE notification SET status = 'SENT', sent_at = now(), problem = NULL WHERE id = ?").param(mail.id()).update();
    }

    /** Tries again later, for as long as the news is of use. A refused address gets only a few tries. */
    public void notSent(Mail mail, String problem, boolean addressRefused) {
        var tooOld = mail.createdAt().plus(properties.giveUpAfter()).isBefore(Instant.now());
        if (tooOld || addressRefused && mail.tries() >= TRIES_IF_REFUSED) {
            giveUp(mail, problem);
            return;
        }
        log.warn("The mail {} about order {} did not go out, try {}: {}", mail.kind(), mail.orderId(), mail.tries(), problem);
        var wait = properties.retryDelay().multipliedBy(1L << Math.min(mail.tries() - 1, 16));
        var next = Instant.now().plus(wait.compareTo(LONGEST_WAIT) < 0 ? wait : LONGEST_WAIT);
        db.sql("UPDATE notification SET next_try = ?, problem = left(?, 500) WHERE id = ?")
                .params(OffsetDateTime.ofInstant(next, ZoneOffset.UTC), problem, mail.id()).update();
    }

    public void giveUp(Mail mail, String problem) {
        log.error("ALERT: gave up on the mail {} about order {}: {}", mail.kind(), mail.orderId(), problem);
        db.sql("UPDATE notification SET status = 'FAILED', problem = left(?, 500) WHERE id = ?").params(problem, mail.id()).update();
    }

    @Transactional(readOnly = true)
    public List<Entry> about(UUID orderId) {
        return db.sql("SELECT kind, subject, status, tries, created_at, sent_at, problem FROM notification WHERE order_id = ? ORDER BY id")
                .param(orderId).query(Entry.class).list();
    }

    /** The mails say who ate what and when. There is no reason to keep that. */
    @Scheduled(cron = "0 30 4 * * *")
    public void forgetOldMails() {
        db.sql("DELETE FROM notification WHERE created_at < now() - interval '30 days'").update();
    }
}
