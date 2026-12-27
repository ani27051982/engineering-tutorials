package com.tutorials.springmvc5.negotiation;

import com.tutorials.springmvc5.catalog.Book;
import org.springframework.core.ResolvableType;
import org.springframework.http.HttpInputMessage;
import org.springframework.http.HttpOutputMessage;
import org.springframework.http.MediaType;
import org.springframework.http.converter.AbstractGenericHttpMessageConverter;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.lang.Nullable;

import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Writes a {@code List<Book>} as CSV, so the same controller method can answer JSON or CSV.
 *
 * <p>Content negotiation in Spring MVC: the controller returns a Java object; Spring asks every
 * registered {@code HttpMessageConverter} "can you write this type as the media type the client
 * wants?" and uses the first that says yes. Adding a converter therefore adds a format to every
 * endpoint that returns that type, without touching the controllers.
 *
 * <p>It is a <em>generic</em> converter because {@code List<Book>} is a parameterised type: a
 * plain converter only sees {@code List.class} and could not tell a list of books from any other
 * list.
 *
 * @author Animesh Kumar Dubey
 */
public class BookCsvHttpMessageConverter extends AbstractGenericHttpMessageConverter<List<Book>> {

    /** The CSV media type, with UTF-8 stated explicitly so spreadsheets read accents correctly. */
    public static final MediaType TEXT_CSV = new MediaType("text", "csv", StandardCharsets.UTF_8);

    /** Registers the converter for text/csv only. */
    public BookCsvHttpMessageConverter() {
        super(TEXT_CSV);
    }

    /**
     * Only writes lists whose element type is {@link Book}.
     *
     * @param type      the full generic return type, e.g. {@code List<Book>}
     * @param clazz     the raw class, e.g. {@code List}
     * @param mediaType the media type requested by the client
     * @return {@code true} if this converter can write the value
     */
    @Override
    public boolean canWrite(@Nullable Type type, Class<?> clazz, @Nullable MediaType mediaType) {
        if (type == null || !List.class.isAssignableFrom(clazz)) {
            return false;
        }
        // ResolvableType unwraps generics: List<Book> -> Book.
        Class<?> element = ResolvableType.forType(type).asCollection().resolveGeneric(0);
        return element != null && Book.class.isAssignableFrom(element) && canWrite(mediaType);
    }

    /** CSV is output-only here: clients cannot POST CSV. */
    @Override
    public boolean canRead(Type type, @Nullable Class<?> contextClass, @Nullable MediaType mediaType) {
        return false;
    }

    @Override
    protected boolean supports(Class<?> clazz) {
        return List.class.isAssignableFrom(clazz);
    }

    /**
     * Writes a header line and one line per book.
     *
     * @param books         the value returned by the controller
     * @param type          its generic type (unused, already checked in canWrite)
     * @param outputMessage the HTTP response body
     * @throws IOException if writing fails
     */
    @Override
    protected void writeInternal(List<Book> books, @Nullable Type type, HttpOutputMessage outputMessage) throws IOException {
        // Do not close the writer's underlying stream ourselves beyond a flush: the container owns it.
        Writer writer = new OutputStreamWriter(outputMessage.getBody(), StandardCharsets.UTF_8);
        writer.write("id,title,author,isbn,year\n");
        for (Book book : books) {
            writer.write(book.getId() + "," + quote(book.getTitle()) + "," + quote(book.getAuthor())
                    + "," + book.getIsbn() + "," + book.getYear() + "\n");
        }
        writer.flush();
    }

    /** Never called because {@link #canRead} is always false. */
    @Override
    protected List<Book> readInternal(Class<? extends List<Book>> clazz, HttpInputMessage inputMessage) {
        throw new HttpMessageNotReadableException("CSV input is not supported", inputMessage);
    }

    /** Never called because {@link #canRead} is always false. */
    @Override
    public List<Book> read(Type type, @Nullable Class<?> contextClass, HttpInputMessage inputMessage) {
        throw new HttpMessageNotReadableException("CSV input is not supported", inputMessage);
    }

    /**
     * RFC 4180 quoting: wrap in quotes when the value has a comma, quote or line break (CR or LF),
     * and double any quotes inside.
     *
     * @param value raw cell value
     * @return the value as one CSV cell
     */
    static String quote(String value) {
        if (value.contains(",") || value.contains("\"") || value.contains("\n") || value.contains("\r")) {
            return '"' + value.replace("\"", "\"\"") + '"';
        }
        return value;
    }
}
