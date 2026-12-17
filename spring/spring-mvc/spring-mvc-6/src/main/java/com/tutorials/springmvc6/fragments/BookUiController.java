package com.tutorials.springmvc6.fragments;

import com.tutorials.springmvc6.catalog.BookService;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.view.FragmentsRendering;

/**
 * Server-rendered HTML for an htmx front end, using Spring 6.2's {@link FragmentsRendering}.
 *
 * <p>htmx updates parts of a page with HTML returned by the server. One user action often
 * changes several parts (here: the list <em>and</em> the counter). Before 6.2 a controller could
 * render only one view per request; {@code FragmentsRendering} renders several views into one
 * response, each with the shared model. htmx sends the {@code HX-Request: true} header, which
 * selects the fragment method below; a normal browser navigation gets the full page.
 *
 * @author Animesh Kumar Dubey
 */
@Controller
public class BookUiController {

    private final BookService service;

    /**
     * @param service the catalogue service
     */
    public BookUiController(BookService service) {
        this.service = service;
    }

    /**
     * Full page for a normal browser request.
     *
     * @param author optional author filter
     * @param model  the shared model
     * @return the view name of the whole page
     */
    @GetMapping("/ui/books")
    public String page(@RequestParam(required = false) String author, Model model) {
        model.addAttribute("books", service.list(author, BookService.MAX_LIMIT));
        return BookViewResolver.PAGE;
    }

    /**
     * Two fragments for an htmx request ({@code headers} narrows the mapping to it).
     *
     * @param author optional author filter
     * @param model  the shared model; each fragment inherits its attributes
     * @return list fragment followed by counter fragment, in one response
     */
    @GetMapping(path = "/ui/books", headers = "HX-Request=true")
    public FragmentsRendering fragments(@RequestParam(required = false) String author, Model model) {
        model.addAttribute("books", service.list(author, BookService.MAX_LIMIT));
        return FragmentsRendering
                .fragment(BookViewResolver.LIST)
                .fragment(BookViewResolver.COUNT)
                .build();
    }
}
