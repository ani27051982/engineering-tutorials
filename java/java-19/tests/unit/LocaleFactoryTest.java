package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.tutorials.java19.localefactory.LocaleFactory;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link LocaleFactory}: Locale.of and localized skeleton patterns.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class LocaleFactoryTest {

    @Test
    void localeOfEqualsTheConstant() {
        assertEquals(Locale.US, LocaleFactory.of("en", "US"));
        assertEquals(Locale.GERMAN, Locale.of("de"));
    }

    @Test
    void localeOfEqualsTheDeprecatedConstructor() {
        assertEquals(LocaleFactory.oldStyle("fr", "CA"), LocaleFactory.of("fr", "CA"));
    }

    @Test
    void languageAndCountryAreNormalised() {
        Locale l = LocaleFactory.of("PT", "br");
        assertEquals("pt", l.getLanguage());
        assertEquals("BR", l.getCountry());
    }

    @Test
    void localeOfRejectsNull() {
        assertThrows(NullPointerException.class, () -> Locale.of(null));
    }

    @Test
    void skeletonFollowsTheLocaleConventions() {
        LocalDate date = LocalDate.of(2022, 9, 20);
        assertEquals("9/20/2022", LocaleFactory.format(date, "yMd", Locale.US));
        assertEquals("20.9.2022", LocaleFactory.format(date, "yMd", Locale.GERMANY));
    }

    @Test
    void invalidSkeletonIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> DateTimeFormatter.ofLocalizedPattern("yyyyy-"));
    }
}
