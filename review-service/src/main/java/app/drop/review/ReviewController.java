package app.drop.review;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

@RestController
class ReviewController {

    private final Reviews reviews;

    ReviewController(Reviews reviews) {
        this.reviews = reviews;
    }

    record NewReview(@NotNull @Min(1) @Max(5) Integer stars,
                     @Size(max = 1000) @Pattern(regexp = Text.STORABLE, message = Text.STORABLE_MESSAGE) String text) {
    }

    record RestaurantReviews(BigDecimal average, long count, List<Reviews.Published> reviews) {
    }

    @GetMapping("/api/reviews")
    RestaurantReviews of(@RequestParam UUID restaurantId) {
        var rating = reviews.rating(restaurantId);
        return new RestaurantReviews(rating.average(), rating.count(), reviews.newest(restaurantId));
    }

    @GetMapping("/api/ratings")
    List<Reviews.Rating> ratings() {
        return reviews.ratings();
    }

    @GetMapping("/api/reviews/orders/{orderId}")
    Reviews.Own own(@PathVariable UUID orderId, @AuthenticationPrincipal Jwt user) {
        return reviews.own(userId(user), orderId);
    }

    @PutMapping("/api/reviews/orders/{orderId}")
    Reviews.Own write(@PathVariable UUID orderId, @Valid @RequestBody NewReview review, @AuthenticationPrincipal Jwt user) {
        // The first name only: a review is public.
        var author = user.getClaimAsString("given_name");
        return reviews.write(userId(user), orderId, review.stars(), review.text() == null ? "" : Text.trim(review.text()),
                author == null ? "A customer" : author);
    }

    private static UUID userId(Jwt user) {
        return UUID.fromString(user.getSubject());
    }
}
