package creational.prototype;

import java.util.ArrayList;
import java.util.List;

/**
 * A mutable part of a {@link Document}: a heading and its paragraphs. It is the nested,
 * mutable data that makes a shallow copy dangerous.
 *
 * @author Animesh Kumar Dubey
 */
public final class Section {

    private String heading;
    private final List<String> paragraphs;

    /**
     * Creates a section.
     *
     * @param heading section heading
     * @param paragraphs initial paragraphs (copied)
     */
    public Section(String heading, List<String> paragraphs) {
        this.heading = heading;
        this.paragraphs = new ArrayList<>(paragraphs);
    }

    /**
     * Deep copy: a new section with its own paragraph list. Strings are immutable, so copying the
     * list is enough; copying each string would be wasted work.
     *
     * @return an independent copy of this section
     */
    public Section deepCopy() {
        return new Section(heading, paragraphs);
    }

    /**
     * The heading.
     *
     * @return the heading text
     */
    public String heading() {
        return heading;
    }

    /**
     * Renames the section.
     *
     * @param heading new heading
     */
    public void setHeading(String heading) {
        this.heading = heading;
    }

    /**
     * The live, mutable paragraph list. Exposed on purpose so the lesson can show that mutating
     * a clone's list leaves the original alone.
     *
     * @return the paragraphs
     */
    public List<String> paragraphs() {
        return paragraphs;
    }
}
