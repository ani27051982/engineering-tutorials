package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.tutorials.java14.currency.AccountingCurrencyExample;
import java.math.BigDecimal;
import java.util.Locale;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for the accounting currency format.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class AccountingCurrencyExampleTest {

    /** Negative amounts get parentheses in accounting style, a minus sign in standard style. */
    @Test
    void negativeAmounts() {
        BigDecimal amount = new BigDecimal("-3.5");
        assertEquals("-$3.50", AccountingCurrencyExample.standard(amount, Locale.US));
        assertEquals("($3.50)", AccountingCurrencyExample.accounting(amount, Locale.US));
    }

    /** Positive amounts look the same in both styles. */
    @Test
    void positiveAmountsAreUnchanged() {
        BigDecimal amount = new BigDecimal("1234.5");
        assertEquals(AccountingCurrencyExample.standard(amount, Locale.US), AccountingCurrencyExample.accounting(amount, Locale.US));
    }

    /** The keyword is carried by the locale itself. */
    @Test
    void localeCarriesTheKeyword() {
        assertEquals("account", AccountingCurrencyExample.US_ACCOUNTING.getUnicodeLocaleType("cf"));
        assertEquals("en-US-u-cf-account", AccountingCurrencyExample.US_ACCOUNTING.toLanguageTag());
    }
}
