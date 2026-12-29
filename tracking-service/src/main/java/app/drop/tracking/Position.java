package app.drop.tracking;

import java.time.Instant;

/** Where a driver was, and when. */
record Position(double lat, double lng, Instant at) {
}
