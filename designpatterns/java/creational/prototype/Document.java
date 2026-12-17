package creational.prototype;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A document with nested mutable data (tags, metadata, sections with paragraph lists): the
 * Prototype pattern's product.
 *
 * <p>New documents are made by copying a configured prototype instead of rebuilding it from
 * scratch. The copy must be <em>deep</em>: a shallow copy would share the {@code tags} list and
 * the {@link Section} objects, so editing the "new" document would silently edit the template.
 *
 * <p>The method is called {@link #deepCopy()} rather than {@code clone()}. Java's
 * {@code Object.clone()}/{@code Cloneable} mechanism is shallow by default, bypasses constructors
 * and forces awkward checked exceptions (Effective Java, item 13); an explicit copy method is
 * clearer.
 *
 * @author Animesh Kumar Dubey
 */
public final class Document {

    private String title;
    private final List<String> tags;
    private final Map<String, String> metadata;
    private final List<Section> sections;

    /**
     * Creates an empty document.
     *
     * @param title document title
     */
    public Document(String title) {
        this(title, List.of(), Map.of(), List.of());
    }

    private Document(String title, List<String> tags, Map<String, String> metadata, List<Section> sections) {
        this.title = title;
        this.tags = new ArrayList<>(tags);
        this.metadata = new LinkedHashMap<>(metadata);
        this.sections = new ArrayList<>(sections.size());
        // The key line of the lesson: copy every nested mutable object, not just the list holding it.
        for (Section s : sections) {
            this.sections.add(s.deepCopy());
        }
    }

    /**
     * Returns a fully independent copy: no list, map or section is shared with this document.
     * Cost is O(total size of the document).
     *
     * @return the deep copy
     */
    public Document deepCopy() {
        return new Document(title, tags, metadata, sections);
    }

    /**
     * The title.
     *
     * @return the title
     */
    public String title() {
        return title;
    }

    /**
     * Changes the title.
     *
     * @param title new title
     */
    public void setTitle(String title) {
        this.title = title;
    }

    /**
     * The live, mutable tag list.
     *
     * @return the tags
     */
    public List<String> tags() {
        return tags;
    }

    /**
     * The live, mutable metadata map.
     *
     * @return the metadata
     */
    public Map<String, String> metadata() {
        return metadata;
    }

    /**
     * The live, mutable section list.
     *
     * @return the sections
     */
    public List<Section> sections() {
        return sections;
    }

    /**
     * Appends a section.
     *
     * @param heading heading of the new section
     * @param paragraphs its paragraphs
     * @return this document, for chaining
     */
    public Document addSection(String heading, String... paragraphs) {
        sections.add(new Section(heading, List.of(paragraphs)));
        return this;
    }
}
