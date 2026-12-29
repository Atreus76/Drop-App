package dropapp.e2e;

import static dropapp.e2e.Api.env;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Stops, kills and reconfigures the containers of the running stack. */
final class Compose {
    static void run(String... args) {
        run(Map.of(), args);
    }

    /** Starts one service again with other settings, and waits until it is healthy. No settings: back to normal. */
    static void configure(String service, Map<String, String> settings) {
        run(settings, "up", "-d", "--no-deps", "--wait", service);
    }

    static void run(Map<String, String> settings, String... args) {
        var command = new ArrayList<>(List.of("docker", "compose", "--progress", "quiet"));
        command.addAll(List.of(args));
        var builder = new ProcessBuilder(command).directory(new File(env("COMPOSE_DIR", ".."))).inheritIO();
        builder.environment().putAll(settings);
        try {
            int exit = builder.start().waitFor();
            if (exit != 0) {
                throw new AssertionError(String.join(" ", command) + " gave " + exit);
            }
        } catch (java.io.IOException | InterruptedException e) {
            throw new AssertionError(e);
        }
    }

    /** Kills the copy of tracking-service behind this port. {@link #run} "start" brings it back. */
    static void killCopy(int port) {
        try {
            var find = new ProcessBuilder("docker", "ps", "-q", "--filter", "publish=" + port).start();
            String id = new String(find.getInputStream().readAllBytes()).strip();
            if (id.isEmpty() || new ProcessBuilder("docker", "kill", id).start().waitFor() != 0) {
                throw new AssertionError("no copy on port " + port);
            }
        } catch (java.io.IOException | InterruptedException e) {
            throw new AssertionError(e);
        }
    }

    /** Another container takes the address of Redis while it is away, as can happen when several restart together. */
    static void moveRedis() {
        String script = """
                set -e
                ip=$(docker inspect -f '{{range .NetworkSettings.Networks}}{{.IPAddress}}{{end}}' drop-app-redis-1)
                net=$(docker inspect -f '{{range $k, $v := .NetworkSettings.Networks}}{{$k}}{{end}}' drop-app-redis-1)
                docker stop drop-app-redis-1
                docker run -d --rm --name tester-ip-holder --network $net redis:8-alpine sleep 600
                docker start drop-app-redis-1
                now=$(docker inspect -f '{{range .NetworkSettings.Networks}}{{.IPAddress}}{{end}}' drop-app-redis-1)
                docker rm -f tester-ip-holder
                [ "$ip" != "$now" ]
                """;
        try {
            if (new ProcessBuilder("bash", "-c", script).inheritIO().start().waitFor() != 0) {
                throw new AssertionError("Redis kept its address");
            }
        } catch (java.io.IOException | InterruptedException e) {
            throw new AssertionError(e);
        }
    }

    private Compose() {}
}
