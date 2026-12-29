package app.drop.restaurant;

/** Rules for text that people type. */
final class Text {

    /** At least one character that is not a space of any kind, including the ones that strip() leaves alone. */
    static final String VISIBLE = "(?s).*[^\\s\\p{Z}].*";
    static final String VISIBLE_MESSAGE = "must not be blank";

    /** PostgreSQL cannot store the character NUL, nor half of a two-part character. */
    static final String STORABLE = "[^\\x00\\p{Cs}]*";
    static final String STORABLE_MESSAGE = "contains a character that cannot be saved";

    private Text() {
    }

    /** Removes all kinds of spaces from both ends. Null stays null. */
    static String trim(String text) {
        return text == null ? null : text.replaceAll("^[\\s\\p{Z}]+|[\\s\\p{Z}]+$", "");
    }
}
