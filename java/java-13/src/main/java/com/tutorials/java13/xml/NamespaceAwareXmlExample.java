package com.tutorials.java13.xml;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import org.xml.sax.ErrorHandler;
import org.xml.sax.SAXException;
import org.xml.sax.SAXParseException;

/**
 * Namespace-aware DOM factories (Java 13): {@code DocumentBuilderFactory.newDefaultNSInstance()}
 * and {@code newNSInstance()}.
 *
 * <p>A long-standing trap: {@code DocumentBuilderFactory.newInstance()} returns a factory that is
 * NOT namespace aware. Its parsers treat {@code <inv:item>} as an element literally named
 * "inv:item", {@code getLocalName()} returns null and {@code getNamespaceURI()} returns null, so
 * code that looks elements up by namespace finds nothing. The fix was to remember
 * {@code setNamespaceAware(true)}. Java 13 adds factories that start namespace aware:
 * <ul>
 *   <li>{@code newDefaultNSInstance()}: the JDK's built-in implementation, namespace aware.</li>
 *   <li>{@code newNSInstance()} / {@code newNSInstance(className, classLoader)}: the usual lookup
 *       (system property, service loader...), namespace aware.</li>
 * </ul>
 * ({@code SAXParserFactory} got the same three methods.)
 *
 * <p>Status: Standard (new API in Java 13).
 *
 * @author Animesh Kumar Dubey
 */
public final class NamespaceAwareXmlExample {

    /** Namespace used by the sample document. */
    public static final String INVENTORY_NS = "urn:tutorial:inventory";

    /** Sample document with a prefixed namespace. */
    public static final String SAMPLE = "<inv:inventory xmlns:inv=\"" + INVENTORY_NS + "\">"
            + "<inv:item sku=\"A1\">Lamp</inv:item><inv:item sku=\"B2\">Desk</inv:item></inv:inventory>";

    private NamespaceAwareXmlExample() {
    }

    /**
     * Parses XML with the given factory.
     *
     * @throws ParserConfigurationException if the factory cannot create a parser
     * @throws SAXException if the XML is not well-formed
     * @throws IOException if reading the input fails
     */
    public static Document parse(DocumentBuilderFactory factory, String xml)
            throws ParserConfigurationException, SAXException, IOException {
        // Secure processing limits entity expansion; a good default for any parser.
        factory.setFeature(javax.xml.XMLConstants.FEATURE_SECURE_PROCESSING, true);
        DocumentBuilder builder = factory.newDocumentBuilder();
        // The default error handler prints "[Fatal Error] ..." to stderr before throwing. We only
        // want the exception (the caller decides what to report), so install a handler that
        // rethrows errors and ignores warnings.
        builder.setErrorHandler(new ErrorHandler() {
            @Override
            public void warning(SAXParseException e) {
                // warnings do not stop parsing; nothing to do
            }

            @Override
            public void error(SAXParseException e) throws SAXException {
                throw e;
            }

            @Override
            public void fatalError(SAXParseException e) throws SAXException {
                throw e;
            }
        });
        return builder.parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
    }

    /** Counts the inventory items found by namespace URI + local name. */
    public static int countItemsByNamespace(Document document) {
        return document.getElementsByTagNameNS(INVENTORY_NS, "item").getLength();
    }

    /** Describes the root element: its tag name, local name and namespace URI. */
    public static String describeRoot(Document document) {
        Element root = document.getDocumentElement();
        return "tagName=" + root.getTagName() + " localName=" + root.getLocalName() + " namespace=" + root.getNamespaceURI();
    }

    /** Reads the sku attributes of the namespaced items, in document order. */
    public static String skus(Document document) {
        NodeList items = document.getElementsByTagNameNS(INVENTORY_NS, "item");
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < items.getLength(); i++) {
            text.append(i == 0 ? "" : ",").append(((Element) items.item(i)).getAttribute("sku"));
        }
        return text.toString();
    }

    /** Prints the walkthrough; deterministic, so the regression suite can compare it with a golden file. */
    public static void demo(PrintStream out) {
        out.println("[STANDARD in Java 13] DocumentBuilderFactory.newDefaultNSInstance / newNSInstance");
        try {
            Document plain = parse(DocumentBuilderFactory.newInstance(), SAMPLE);
            out.println("newInstance():          " + describeRoot(plain) + ", items by namespace=" + countItemsByNamespace(plain));
            Document ns = parse(DocumentBuilderFactory.newDefaultNSInstance(), SAMPLE);
            out.println("newDefaultNSInstance(): " + describeRoot(ns) + ", items by namespace=" + countItemsByNamespace(ns));
            out.println("skus = " + skus(ns));
            out.println("newNSInstance().isNamespaceAware() = " + DocumentBuilderFactory.newNSInstance().isNamespaceAware()
                    + ", newInstance().isNamespaceAware() = " + DocumentBuilderFactory.newInstance().isNamespaceAware());
        } catch (ParserConfigurationException | SAXException | IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
