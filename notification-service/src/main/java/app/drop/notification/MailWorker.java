package app.drop.notification;

import app.drop.notification.Notifications.Mail;
import jakarta.annotation.PreDestroy;
import jakarta.mail.MessagingException;
import jakarta.mail.internet.AddressException;
import jakarta.mail.internet.InternetAddress;
import org.eclipse.angus.mail.smtp.SMTPAddressFailedException;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;

/** Sends the mails that are due, a few at a time. */
@Component
class MailWorker {

    private static final int MAX = 4;

    private final Notifications notifications;
    private final Customers customers;
    private final JavaMailSender mailServer;
    private final NotificationProperties properties;
    private final Traces traces;
    private final ExecutorService threads = Executors.newFixedThreadPool(MAX);
    private final Semaphore free = new Semaphore(MAX);

    MailWorker(Notifications notifications, Customers customers, JavaMailSender mailServer, NotificationProperties properties,
               Traces traces) {
        this.notifications = notifications;
        this.customers = customers;
        this.mailServer = mailServer;
        this.properties = properties;
        this.traces = traces;
    }

    @Scheduled(fixedDelay = 200)
    void sendAllThatAreDue() {
        var limit = free.availablePermits(); // only this method takes permits, so they stay available
        if (limit == 0) {
            return;
        }
        for (var mail : notifications.takeDue(limit)) {
            free.acquireUninterruptibly();
            threads.submit(() -> {
                try {
                    traces.goOn(mail.trace(), "send mail", mail.orderId(), () -> send(mail));
                } finally {
                    free.release();
                }
            });
        }
    }

    private void send(Mail mail) {
        try {
            var customer = customers.find(mail.customerId()).orElse(null);
            if (customer == null) {
                notifications.giveUp(mail, "This customer has no mail address.");
                return;
            }
            var message = mailServer.createMimeMessage();
            var helper = new MimeMessageHelper(message, "UTF-8");
            helper.setFrom(new InternetAddress(properties.from()));
            helper.setTo(customer.email());
            helper.setSubject(mail.subject());
            helper.setText("Hi " + customer.firstName() + ",\n\n" + mail.body());
            // The same at every try, so that a mail program can recognise a mail that was sent twice.
            message.setHeader("Message-ID", "<%s.%s@drop-app>".formatted(mail.orderId(), mail.kind().toLowerCase()));
            mailServer.send(message);
        } catch (MessagingException | RuntimeException e) {
            notifications.notSent(mail, e.toString(), isAddressRefused(e));
            return;
        }
        // Dying right here is the one case in which a customer gets the same mail twice.
        notifications.sent(mail);
    }

    /** "No such mailbox", as opposed to a mail server that is away or busy. */
    static boolean isAddressRefused(Throwable e) {
        if (e instanceof MailSendException several) {
            for (var one : several.getMessageExceptions()) {
                if (isAddressRefused(one)) {
                    return true;
                }
            }
        }
        for (var cause = e; cause != null; cause = cause instanceof MessagingException m ? m.getNextException() : cause.getCause()) {
            if (cause instanceof AddressException || cause instanceof SMTPAddressFailedException refused && refused.getReturnCode() >= 500) {
                return true;
            }
        }
        return false;
    }

    @PreDestroy
    void stop() {
        threads.close();
    }
}
