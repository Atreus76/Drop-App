package app.drop.messages;

import com.fasterxml.jackson.annotation.JsonSubTypes;

import java.math.BigDecimal;
import java.util.UUID;

/** What customers think of a restaurant. */
@JsonSubTypes(@JsonSubTypes.Type(ReviewEvent.RatingChanged.class))
public sealed interface ReviewEvent extends Message {

    /** Of two, the one with the higher version is newer. */
    record RatingChanged(UUID restaurantId, long version, BigDecimal average, long count) implements ReviewEvent {
        @Override
        public UUID key() {
            return restaurantId;
        }
    }
}
