package app.drop.search;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

@RestController
class SearchController {

    private static final int MAX_WORDS = 8;
    private static final int MAX_RESTAURANTS = 30;
    private static final int MAX_DISHES = 6; // per restaurant

    record Hit(UUID id, String name, String description, BigDecimal average, long reviewCount, List<DishHit> dishes) {
    }

    record DishHit(UUID id, String name, long price) {
    }

    private record Row(UUID id, String name, String description, BigDecimal average, long reviewCount,
                       UUID dishId, String dishName, Long price) {
    }

    private final JdbcClient db;

    SearchController(JdbcClient db) {
        this.db = db;
    }

    /** Every word must be found in the restaurant or the dish. If nothing is, words that are almost the same count too. */
    @GetMapping("/api/search")
    List<Hit> search(@RequestParam @NotBlank @Size(max = 100) String q) {
        var words = Words.of(q);
        if (words.isEmpty()) {
            return List.of(); // only signs, such as "%"
        }
        words = words.subList(0, Math.min(words.size(), MAX_WORDS));
        var exact = find(words, (column, i) -> column + " LIKE '% ' || :word" + i + " || '%'");
        if (!exact.isEmpty()) {
            return exact;
        }
        var all = words;
        // In a short word, one other letter makes another word: "com" is not almost "bun".
        return find(words, (column, i) -> all.get(i).length() < 4
                ? column + " LIKE '% ' || :word" + i + " || '%'"
                : "word_similarity(:word" + i + ", " + column + ") >= 0.5");
    }

    private List<Hit> find(List<String> words, BiFunction<String, Integer, String> matches) {
        // The words are parameters. Only their numbers become part of the SQL.
        var everyWord = IntStream.range(0, words.size()).mapToObj(i -> matches.apply("e.all_words", i)).collect(Collectors.joining(" AND "));
        var aWordOfTheDish = IntStream.range(0, words.size()).mapToObj(i -> matches.apply("e.own_words", i)).collect(Collectors.joining(" OR "));
        var query = db.sql("""
                WITH hit AS (
                    SELECT e.restaurant_id, e.dish_id, e.name, e.price,
                           row_number() OVER (PARTITION BY e.restaurant_id ORDER BY e.dish_id IS NOT NULL, e.name, e.dish_id) AS place,
                           bool_or(e.dish_id IS NULL) OVER (PARTITION BY e.restaurant_id) AS by_restaurant
                    FROM entry e
                    WHERE (%s) AND (e.dish_id IS NULL OR %s)
                ), best AS (
                    SELECT h.restaurant_id, h.by_restaurant, g.average, coalesce(g.count, 0) AS review_count
                    FROM hit h LEFT JOIN rating g USING (restaurant_id)
                    WHERE h.place = 1
                    ORDER BY h.by_restaurant DESC, g.average DESC NULLS LAST, h.restaurant_id
                    LIMIT :restaurants
                )
                SELECT r.id, r.name, r.description, b.average, b.review_count,
                       h.dish_id, h.name AS dish_name, h.price
                FROM best b JOIN restaurant r ON r.id = b.restaurant_id
                     JOIN hit h ON h.restaurant_id = b.restaurant_id AND h.place <= :dishes
                ORDER BY b.by_restaurant DESC, b.average DESC NULLS LAST, b.restaurant_id, h.place""".formatted(everyWord, "(" + aWordOfTheDish + ")"))
                .param("restaurants", MAX_RESTAURANTS).param("dishes", MAX_DISHES + 1); // the restaurant itself has a row too
        for (var i = 0; i < words.size(); i++) {
            query = query.param("word" + i, words.get(i));
        }
        var hits = new LinkedHashMap<UUID, Hit>();
        for (var row : query.query(Row.class).list()) {
            var hit = hits.computeIfAbsent(row.id(), id ->
                    new Hit(id, row.name(), row.description(), row.average(), row.reviewCount(), new ArrayList<>()));
            if (row.dishId() != null && hit.dishes().size() < MAX_DISHES) {
                hit.dishes().add(new DishHit(row.dishId(), row.dishName(), row.price()));
            }
        }
        return List.copyOf(hits.values());
    }
}
