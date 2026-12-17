package com.tutorials.java21.emoji;

import java.io.PrintStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Emoji properties in Java 21: {@code Character.isEmoji} and five related methods, plus the same
 * properties in regular expressions ({@code \p{IsEmoji}}).
 *
 * <p>Emoji detection used to need hand-maintained code-point ranges or a third-party library.
 * Java 21 exposes the Unicode emoji properties (UTS #51) directly:
 * <ul>
 *   <li>{@link Character#isEmoji(int)}: has the Emoji property. Surprise: the digits 0-9, '#' and '*'
 *       are emoji (they start keycap sequences), so "is an emoji" is not "looks like a picture";</li>
 *   <li>{@link Character#isEmojiPresentation(int)}: shown as a picture by default;</li>
 *   <li>{@link Character#isEmojiModifier(int)}: a skin-tone modifier such as U+1F3FB;</li>
 *   <li>{@link Character#isEmojiModifierBase(int)}: can take a skin-tone modifier (e.g. thumbs up);</li>
 *   <li>{@link Character#isEmojiComponent(int)}: used inside emoji sequences (digits, modifiers, ZWJ);</li>
 *   <li>{@link Character#isExtendedPictographic(int)}: the property used for grapheme segmentation.</li>
 * </ul>
 * All methods take an {@code int} code point: most emoji are outside the 16-bit {@code char} range,
 * so iterate with {@link String#codePoints()} rather than {@code charAt}.
 *
 * @author Animesh Kumar Dubey
 */
public final class EmojiExample {

    private EmojiExample() {
    }

    /**
     * Lists the six emoji properties of one code point as a compact flag string.
     *
     * @param codePoint a Unicode code point
     * @return e.g. "U+1F600 emoji=true presentation=true modifier=false base=false component=false pictographic=true"
     */
    public static String properties(int codePoint) {
        return String.format(Locale.ROOT, "U+%04X emoji=%b presentation=%b modifier=%b base=%b component=%b pictographic=%b",
                codePoint,
                Character.isEmoji(codePoint),
                Character.isEmojiPresentation(codePoint),
                Character.isEmojiModifier(codePoint),
                Character.isEmojiModifierBase(codePoint),
                Character.isEmojiComponent(codePoint),
                Character.isExtendedPictographic(codePoint));
    }

    /**
     * Counts code points that are displayed as pictures by default.
     *
     * @param text any text
     * @return number of emoji-presentation code points
     */
    public static long countPictureEmoji(String text) {
        // codePoints() yields whole code points, so surrogate pairs are handled correctly.
        return text.codePoints().filter(Character::isEmojiPresentation).count();
    }

    /**
     * Replaces every default-picture emoji with a placeholder using the new regex property.
     *
     * @param text any text
     * @param placeholder replacement
     * @return the text with emoji replaced
     */
    public static String maskEmoji(String text, String placeholder) {
        // \p{IsEmoji_Presentation} is usable in java.util.regex since Java 21.
        return text.replaceAll("\\p{IsEmoji_Presentation}", placeholder);
    }

    /**
     * Returns the code points of {@code text} that have the Emoji property, as U+XXXX strings.
     *
     * @param text any text
     * @return the emoji code points
     */
    public static List<String> emojiCodePoints(String text) {
        List<String> result = new ArrayList<>();
        text.codePoints().filter(Character::isEmoji).forEach(cp -> result.add(String.format(Locale.ROOT, "U+%04X", cp)));
        return result;
    }

    /**
     * Prints the walkthrough (code points are printed as U+XXXX so any console can show them).
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Emoji properties (Java 21) ==");
        for (int cp : new int[] {0x1F600, 0x1F44D, 0x1F3FB, 0x2764, '7', 'A'}) {
            out.println(properties(cp));
        }
        String text = "Ship it \uD83D\uDE80 now \uD83D\uDC4D";
        out.println("countPictureEmoji(\"Ship it <rocket> now <thumbs up>\") = " + countPictureEmoji(text));
        out.println("maskEmoji(...) = " + maskEmoji(text, "[emoji]"));
        out.println("emojiCodePoints(\"Room 7\") = " + emojiCodePoints("Room 7") + "  <- the digit 7 is an emoji!");
    }

    /**
     * Runs the demo on the console.
     *
     * @param args unused
     */
    public static void main(String[] args) {
        demo(System.out);
    }
}
