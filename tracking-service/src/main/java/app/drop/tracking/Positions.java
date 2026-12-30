package app.drop.tracking;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.geo.Distance;
import org.springframework.data.geo.Metrics;
import org.springframework.data.geo.Point;
import org.springframework.data.redis.connection.RedisGeoCommands.GeoSearchCommandArgs;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.domain.geo.GeoReference;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Repository;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * The latest position of every driver, in Redis: {@code positions} answers "who is near", {@code seen} says when each
 * driver last reported. Fast and slightly wrong is fine here. Who gets a job is decided by delivery-service.
 */
@Repository
class Positions {

    private static final String POSITIONS = "positions";
    private static final String SEEN = "seen";
    private static final Distance NEAR = new Distance(10, Metrics.KILOMETERS);
    private static final int MOST = 5000;
    private static final Duration FORGET_AFTER = Duration.ofMinutes(10);

    private final StringRedisTemplate redis;
    private final Duration silence;

    Positions(StringRedisTemplate redis, @Value("${drop.driver-silence}") Duration silence) {
        this.redis = redis;
        this.silence = silence;
    }

    void save(UUID driverId, Position position) {
        redis.opsForGeo().add(POSITIONS, new Point(position.lng(), position.lat()), driverId.toString());
        redis.opsForZSet().add(SEEN, driverId.toString(), position.at().toEpochMilli());
    }

    Optional<Position> latest(UUID driverId) {
        var points = redis.opsForGeo().position(POSITIONS, driverId.toString());
        var seen = redis.opsForZSet().score(SEEN, driverId.toString());
        if (points == null || points.isEmpty() || points.getFirst() == null || seen == null) {
            return Optional.empty();
        }
        return Optional.of(new Position(points.getFirst().getY(), points.getFirst().getX(), Instant.ofEpochMilli(seen.longValue())));
    }

    /**
     * The {@code limit} nearest drivers within 10 km who gave a sign of life, nearest first. Redis does not know who is
     * silent, so the silent ones take places in its answer. If that leaves too few, we look at more.
     */
    List<UUID> nearest(double lat, double lng, int limit) {
        var wanted = Math.clamp(limit, 1, MOST);
        for (var look = wanted; ; look = Math.min(look * 4, MOST)) {
            var ids = inOrder(lat, lng, look);
            var alive = alive(ids);
            if (alive.size() >= wanted || ids.size() < look || look == MOST) {
                return alive.stream().limit(wanted).toList();
            }
        }
    }

    private List<String> inOrder(double lat, double lng, int count) {
        var found = redis.opsForGeo().search(POSITIONS, GeoReference.fromCoordinate(lng, lat), NEAR,
                GeoSearchCommandArgs.newGeoSearchArgs().sortAscending().limit(count));
        return found == null ? List.of() : found.getContent().stream().map(r -> r.getContent().getName()).toList();
    }

    private List<UUID> alive(List<String> ids) {
        if (ids.isEmpty()) {
            return List.of();
        }
        var seen = redis.opsForZSet().score(SEEN, ids.toArray());
        var aliveSince = Instant.now().minus(silence).toEpochMilli();
        var alive = new ArrayList<UUID>();
        for (int i = 0; i < ids.size(); i++) {
            if (seen.get(i) != null && seen.get(i) > aliveSince) {
                alive.add(UUID.fromString(ids.get(i)));
            }
        }
        return alive;
    }

    /** A driver who reports at this very moment may be forgotten too. Three seconds later they are back. */
    @Scheduled(fixedDelay = 60_000)
    void forgetTheSilent() {
        var until = Instant.now().minus(FORGET_AFTER).toEpochMilli();
        var silent = redis.opsForZSet().rangeByScore(SEEN, 0, until);
        if (silent != null && !silent.isEmpty()) {
            redis.opsForGeo().remove(POSITIONS, silent.toArray(String[]::new));
            redis.opsForZSet().remove(SEEN, silent.toArray());
        }
    }
}
