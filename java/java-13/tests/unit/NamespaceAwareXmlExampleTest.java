package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java13.xml.NamespaceAwareXmlExample;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Document;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.xml.sax.SAXException;

/**
 * Unit tests for {@link NamespaceAwareXmlExample}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class NamespaceAwareXmlExampleTest {

    /** The new factories are namespace aware, newInstance is not. */
    @Test
    void factoryDefaults() {
        assertTrue(DocumentBuilderFactory.newDefaultNSInstance().isNamespaceAware());
        assertTrue(DocumentBuilderFactory.newNSInstance().isNamespaceAware());
        assertFalse(DocumentBuilderFactory.newInstance().isNamespaceAware());
    }

    /** Namespace lookups work only with a namespace-aware parser. */
    @Test
    void lookupsByNamespace() throws Exception {
        Document ns = NamespaceAwareXmlExample.parse(DocumentBuilderFactory.newDefaultNSInstance(), NamespaceAwareXmlExample.SAMPLE);
        assertEquals(2, NamespaceAwareXmlExample.countItemsByNamespace(ns));
        assertEquals("A1,B2", NamespaceAwareXmlExample.skus(ns));
        assertEquals("tagName=inv:inventory localName=inventory namespace=urn:tutorial:inventory",
                NamespaceAwareXmlExample.describeRoot(ns));
        Document plain = NamespaceAwareXmlExample.parse(DocumentBuilderFactory.newInstance(), NamespaceAwareXmlExample.SAMPLE);
        assertEquals(0, NamespaceAwareXmlExample.countItemsByNamespace(plain));
        assertEquals("tagName=inv:inventory localName=null namespace=null", NamespaceAwareXmlExample.describeRoot(plain));
    }

    /** Malformed XML is a SAXException. */
    @Test
    void malformed() {
        assertThrows(SAXException.class,
                () -> NamespaceAwareXmlExample.parse(DocumentBuilderFactory.newDefaultNSInstance(), "<a><b></a>"));
    }

    /** An undeclared prefix is an error only when namespaces are on. */
    @Test
    void undeclaredPrefix() throws Exception {
        String xml = "<x:root/>";
        assertThrows(SAXException.class,
                () -> NamespaceAwareXmlExample.parse(DocumentBuilderFactory.newDefaultNSInstance(), xml));
        assertEquals("x:root", NamespaceAwareXmlExample.parse(DocumentBuilderFactory.newInstance(), xml)
                .getDocumentElement().getTagName());
    }

    /** With a validating factory a document that breaks its DTD is rejected, not just reported. */
    @Test
    void validityErrorsAreRethrown() {
        DocumentBuilderFactory validating = DocumentBuilderFactory.newDefaultNSInstance();
        validating.setValidating(true);
        String xml = "<!DOCTYPE a [<!ELEMENT a EMPTY>]><a><b/></a>";
        assertThrows(SAXException.class, () -> NamespaceAwareXmlExample.parse(validating, xml));
    }
}
