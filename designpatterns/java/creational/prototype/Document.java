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

    /**
     * Runnable demo of the Prototype lesson: an invoice template is registered once, every
     * {@code create} returns an independent deep copy, and changing a copy's nested sections, tags
     * or metadata never touches the template. An unknown template name is rejected.
     *
     * <p>Run from {@code designpatterns/java}: {@code make run CLASS=creational.prototype.Document}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Prototype: Document ==");
        Document template = new Document("Invoice").addSection("Items").addSection("Terms", "Pay within 30 days");
        template.tags().add("finance");
        template.metadata().put("currency", "EUR");
        PrototypeRegistry registry = new PrototypeRegistry();
        registry.register("invoice", template);
        System.out.println("register(\"invoice\") -> names " + registry.names());

        Document mine = registry.create("invoice");
        mine.setTitle("Invoice #42");
        mine.sections().get(0).paragraphs().add("1 x Widget");
        mine.tags().add("customer-acme");
        mine.metadata().put("currency", "USD");
        System.out.println("copy edited -> title=" + mine.title() + ", items=" + mine.sections().get(0).paragraphs()
                + ", tags=" + mine.tags() + ", metadata=" + mine.metadata());
        // A shallow copy would share the nested lists; the deep copy keeps the template pristine.
        Document fresh = registry.create("invoice");
        System.out.println("next create -> title=" + fresh.title() + ", items=" + fresh.sections().get(0).paragraphs()
                + ", tags=" + fresh.tags() + ", metadata=" + fresh.metadata());
        // register() stored its own deep copy, so editing the original object afterwards is harmless too.
        template.setTitle("Changed after register");
        System.out.println("original renamed after register -> registry copy title " + registry.create("invoice").title());
        try {
            registry.create("receipt");
        } catch (IllegalArgumentException e) {
            System.out.println("create(\"receipt\") -> error: " + e.getMessage());
        }
    }
}
