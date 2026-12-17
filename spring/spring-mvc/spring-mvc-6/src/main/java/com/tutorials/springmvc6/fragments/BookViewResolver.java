package com.tutorials.springmvc6.fragments;

import com.tutorials.springmvc6.catalog.Book;
import org.springframework.web.servlet.View;
import org.springframework.web.servlet.ViewResolver;
import org.springframework.web.util.HtmlUtils;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * A minimal {@link ViewResolver} that renders the three HTML views of the UI from Java text
 * blocks, so the fragment example needs no template engine.
 *
 * <p>In a real application you would use Thymeleaf, FreeMarker or JSP; Spring MVC only needs
 * "something that turns a view name into a {@link View}". Writing one by hand shows that
 * contract: {@code View.render(model, request, response)}.
 *
 * <ul>
 *   <li>{@code books/page}: the full HTML page (first load).</li>
 *   <li>{@code books/list}: only the {@code <ul>} fragment.</li>
 *   <li>{@code books/count}: only the counter fragment, marked for an htmx out-of-band swap.</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
public class BookViewResolver implements ViewResolver {

    /** View name of the full page. */
    public static final String PAGE = "books/page";
    /** View name of the list fragment. */
    public static final String LIST = "books/list";
    /** View name of the counter fragment. */
    public static final String COUNT = "books/count";

    /** The views by name; View has one abstract method, so each one is a lambda. */
    private final Map<String, View> views = Map.of(
            PAGE, html(model -> """
                    <!DOCTYPE html>
                    <html lang="en">
                    <head><title>Catalogue</title></head>
                    <body>
                    %s%s</body>
                    </html>
                    """.formatted(count(model), list(model))),
            LIST, html(BookViewResolver::list),
            COUNT, html(BookViewResolver::count));

    /**
     * @param viewName the logical view name returned by a controller
     * @param locale   the request locale (unused: one language)
     * @return the view, or {@code null} so another resolver may try (the ViewResolver contract)
     */
    @Override
    public View resolveViewName(String viewName, Locale locale) {
        return views.get(viewName);
    }

    /** Text block for the list; every value is HTML-escaped (XSS protection). */
    @SuppressWarnings("unchecked")
    private static String list(Map<String, ?> model) {
        List<Book> books = (List<Book>) model.get("books");
        String items = books.stream()
                .map(b -> "  <li>" + HtmlUtils.htmlEscape(b.title()) + " (" + b.year() + ")</li>\n")
                .collect(Collectors.joining());
        return "<ul id=\"book-list\">\n" + items + "</ul>\n";
    }

    /** The counter; hx-swap-oob lets htmx replace it wherever it is on the page. */
    @SuppressWarnings("unchecked")
    private static String count(Map<String, ?> model) {
        List<Book> books = (List<Book>) model.get("books");
        return "<p id=\"book-count\" hx-swap-oob=\"true\">" + books.size() + " books</p>\n";
    }

    /** Adapts "model to HTML string" into a View writing text/html in UTF-8. */
    private static View html(java.util.function.Function<Map<String, ?>, String> template) {
        return new View() {
            @Override
            public String getContentType() {
                return "text/html;charset=UTF-8";
            }

            @Override
            public void render(Map<String, ?> model, jakarta.servlet.http.HttpServletRequest request,
                               jakarta.servlet.http.HttpServletResponse response) throws Exception {
                response.setContentType(getContentType());
                response.getOutputStream().write(template.apply(model).getBytes(StandardCharsets.UTF_8));
            }
        };
    }
}
