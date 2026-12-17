package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java21.emoji.EmojiExample;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link EmojiExample} and the Java 21 emoji properties.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class EmojiExampleTest {

    /** U+1F600 has every emoji property except modifier, base and component. */
    @Test
    void grinningFaceProperties() {
        assertEquals("U+1F600 emoji=true presentation=true modifier=false base=false component=false pictographic=true",
                EmojiExample.properties(0x1F600));
    }

    /** Skin-tone code points modify a base emoji such as thumbs up. */
    @Test
    void skinToneIsAModifier() {
        assertTrue(Character.isEmojiModifier(0x1F3FB));
        assertTrue(Character.isEmojiModifierBase(0x1F44D)); // thumbs up accepts a skin tone
    }

    /** Ordinary letters are not emoji, so plain text counts zero. */
    @Test
    void lettersAreNotEmoji() {
        assertFalse(Character.isEmoji('A'));
        assertEquals(0, EmojiExample.countPictureEmoji("plain text"));
    }

    /** Digits have the Emoji property (keycap sequences) but are not shown as pictures. */
    @Test
    void digitsAreEmojiButNotPictures() {
        assertEquals(List.of("U+0031", "U+0032"), EmojiExample.emojiCodePoints("a1b2"));
        assertEquals(0, EmojiExample.countPictureEmoji("123"));
    }

    /** Counting works on code points: a surrogate pair is one emoji, not two chars. */
    @Test
    void surrogatePairsCountAsOneEmoji() {
        assertEquals(1, EmojiExample.countPictureEmoji("\uD83D\uDE00")); // two chars, one code point
    }

    /** The regex property \p{IsEmoji} (new in 21) finds emoji in a string. */
    @Test
    void regexPropertyMasksEmoji() {
        assertEquals("go [e]!", EmojiExample.maskEmoji("go \uD83D\uDE80!", "[e]"));
    }
}
