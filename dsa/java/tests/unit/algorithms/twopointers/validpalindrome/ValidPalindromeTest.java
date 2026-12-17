package unit.algorithms.twopointers.validpalindrome;

import algorithms.twopointers.validpalindrome.ValidPalindrome;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit tests for {@link ValidPalindrome}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ValidPalindromeTest {

    @Test
    void isPalindrome() {
        assertTrue(ValidPalindrome.isPalindrome("A man, a plan, a canal: Panama"));
        assertTrue(ValidPalindrome.isPalindrome(""));
        assertTrue(ValidPalindrome.isPalindrome(" .,"));
        assertTrue(ValidPalindrome.isPalindrome("No 'x' in Nixon"));
        assertFalse(ValidPalindrome.isPalindrome("race a car"));
        assertFalse(ValidPalindrome.isPalindrome("ab"));
        assertFalse(ValidPalindrome.isPalindrome("0P"), "digits and letters are different characters");
    }
}
