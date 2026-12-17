package com.tutorials.springai1.tools;

import java.util.List;

import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

import com.tutorials.springai1.catalog.Book;
import com.tutorials.springai1.catalog.BookCatalog;

/**
 * Tools the model may call: plain Java methods marked with {@link Tool}.
 *
 * <p>Spring AI turns each method into a {@code ToolCallback}: the name, the description and a JSON
 * schema of the parameters are sent to the model; when the model answers with a tool call, the
 * framework parses the JSON arguments, invokes the method and sends the (JSON-serialised) result
 * back. Good descriptions matter: they are the model's only documentation.
 *
 * <p>Tools run your code with arguments chosen by a model, so validate them like any user input.
 *
 * @author Animesh Kumar Dubey
 */
@Component
public class LibraryTools {

    /** Tool-context key for the signed-in member; set by the app, never by the model. */
    public static final String MEMBER_ID = "memberId";

    private final BookCatalog catalog;

    /**
     * Creates the tools.
     *
     * @param catalog the book catalogue the tools read
     */
    public LibraryTools(BookCatalog catalog) {
        this.catalog = catalog;
    }

    /**
     * Availability of one book.
     *
     * @param title full or partial title
     * @return a one-line availability statement
     */
    @Tool(description = "Check how many copies of a book are available to borrow right now")
    public String checkAvailability(@ToolParam(description = "Full or partial book title") String title) {
        return catalog.findByTitle(title)
                .map(b -> b.title() + ": " + b.available() + " of " + b.copies() + " copies available")
                .orElse("No book titled '" + title + "' in the catalogue");
    }

    /**
     * Books of an author.
     *
     * @param author full or partial author name
     * @return labels of the author's books, empty when none
     */
    @Tool(description = "List the books in the catalogue written by an author")
    public List<String> findBooksByAuthor(@ToolParam(description = "Author name or surname") String author) {
        return catalog.findByAuthor(author).stream().map(Book::label).toList();
    }

    /**
     * Reserves a book for the signed-in member. {@code returnDirect = true}: the confirmation goes
     * straight to the user, the model does not get a second turn to reword it.
     *
     * <p>{@link ToolContext} carries data from the application to the tool (here: who is signed in)
     * without ever showing it to the model, so the model cannot reserve books for someone else.
     * {@link PlainTextResultConverter} keeps the confirmation free of JSON quotes.
     *
     * @param title       full or partial title chosen by the model
     * @param toolContext context set with {@code .toolContext(Map)} on the ChatClient request
     * @return the confirmation text
     */
    @Tool(description = "Reserve a book for the current library member", returnDirect = true,
            resultConverter = PlainTextResultConverter.class)
    public String reserveBook(@ToolParam(description = "Full or partial book title") String title,
                              ToolContext toolContext) {
        Object member = toolContext.getContext().get(MEMBER_ID);
        if (member == null) {
            return "Please sign in to reserve books.";
        }
        return catalog.findByTitle(title)
                // A deterministic reservation number keeps the example reproducible.
                .map(b -> "Reserved " + b.title() + " for member " + member + " (reservation R-" + member + "-" + b.id() + ")")
                .orElse("No book titled '" + title + "' in the catalogue");
    }
}
