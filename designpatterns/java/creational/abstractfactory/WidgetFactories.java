package creational.abstractfactory;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Looks up the concrete factory for a theme name. This is the only place that maps a name (from
 * configuration, a user setting, an event) to a concrete factory class.
 *
 * @author Animesh Kumar Dubey
 */
public final class WidgetFactories {

    /** Theme name to constructor: a fresh factory per lookup keeps callers independent. */
    private static final Map<String, Supplier<WidgetFactory>> FACTORIES = Map.of(
            "light", LightThemeFactory::new,
            "dark", DarkThemeFactory::new);

    private WidgetFactories() {
    }

    /**
     * Returns the factory for a theme. The name is trimmed and matched case-insensitively.
     *
     * @param theme theme name such as {@code "dark"} or {@code " Light "}
     * @return a new factory for that theme
     * @throws UnknownThemeException if the name is null, blank or not a known theme
     */
    public static WidgetFactory factoryFor(String theme) {
        Supplier<WidgetFactory> maker = theme == null ? null : FACTORIES.get(theme.trim().toLowerCase(Locale.ROOT));
        if (maker == null) {
            // No fallback to a default theme: a typo in the configuration must be loud.
            throw new UnknownThemeException(theme);
        }
        return maker.get();
    }

    /**
     * The known theme names.
     *
     * @return {@code [dark, light]}, sorted
     */
    public static List<String> themes() {
        return FACTORIES.keySet().stream().sorted().toList();
    }
}
