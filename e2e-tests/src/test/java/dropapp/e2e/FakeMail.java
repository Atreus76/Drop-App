package dropapp.e2e;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/** A mail server with bad habits. notification-service reaches it when it is started with {@link #SETTINGS}. */
final class FakeMail implements AutoCloseable {
    static final int PORT = 2525;
    static final Map<String, String> SETTINGS = Map.of("MAIL_HOST", "host.docker.internal", "MAIL_PORT", "" + PORT, "MAIL_RETRY_DELAY", "200ms");

    /** The Message-ID of every mail that was taken, such as {@code <order>.confirmed@drop-app}. */
    final List<String> taken = new CopyOnWriteArrayList<>();
    /** Every connection is accepted and never answered. */
    volatile boolean silent;
    /** Mails to this address are refused for good. */
    volatile String unknownAddress = "nobody";
    /** How long it thinks after a mail has arrived. */
    volatile long thinks;
    volatile int connections;
    private final ServerSocket server;

    FakeMail() throws IOException {
        server = new ServerSocket(PORT);
        Thread.ofVirtual().start(() -> {
            while (!server.isClosed()) {
                try {
                    Socket socket = server.accept();
                    connections++;
                    Thread.ofVirtual().start(() -> talk(socket));
                } catch (IOException e) {
                    return;
                }
            }
        });
    }

    private void talk(Socket socket) {
        try (socket) {
            if (silent) {
                Thread.sleep(60_000);
                return;
            }
            var in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            say(socket, "220 fake");
            String id = null;
            for (String line = in.readLine(); line != null; line = in.readLine()) {
                String command = line.toUpperCase();
                if (command.startsWith("DATA")) {
                    say(socket, "354 go on");
                    for (line = in.readLine(); !line.equals("."); line = in.readLine()) {
                        if (line.toLowerCase().startsWith("message-id:")) {
                            id = line.substring(line.indexOf('<') + 1, line.indexOf('>'));
                        }
                    }
                    taken.add(id);
                    Thread.sleep(thinks);
                    say(socket, "250 taken");
                } else if (command.startsWith("RCPT") && line.contains(unknownAddress)) {
                    say(socket, "550 no such mailbox");
                } else if (command.startsWith("QUIT")) {
                    say(socket, "221 bye");
                    return;
                } else {
                    say(socket, "250 ok");
                }
            }
        } catch (IOException | InterruptedException e) {
            // the other side is gone
        }
    }

    private static void say(Socket socket, String line) throws IOException {
        socket.getOutputStream().write((line + "\r\n").getBytes(StandardCharsets.UTF_8));
    }

    long count(String order, String kind) {
        return taken.stream().filter(id -> id.startsWith(order + "." + kind)).count();
    }

    @Override
    public void close() throws IOException {
        server.close();
    }
}
