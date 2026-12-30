package app.drop.review;

/** Rules for text that people type. */
final class Text {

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
