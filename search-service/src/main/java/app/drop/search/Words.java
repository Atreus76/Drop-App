package app.drop.search;

import java.text.Normalizer;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/** Turns text into plain words, so that "pho" finds "Phở". What people type goes through the same steps. */
final class Words {

    private Words() {
    }

    /** Only small letters without accents and digits remain, so no character of SQL's LIKE can get through. */
    static List<String> of(String text) {
        var plain = Normalizer.normalize(text, Normalizer.Form.NFKD).replaceAll("\\p{M}+", "").toLowerCase(Locale.ROOT)
                .replace('đ', 'd') // a letter of its own, not a d with an accent
                .replaceAll("[^\\p{L}\\p{N}]+", " ").strip();
        return plain.isEmpty() ? List.of() : Arrays.stream(plain.split(" ")).distinct().toList();
    }

    /** With a space around every word, "% pho%" finds the beginning of a word and nothing inside one. */
    static String line(String... texts) {
        return " " + String.join(" ", of(String.join(" ", texts))) + " ";
    }
}
