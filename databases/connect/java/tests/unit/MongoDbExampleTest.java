package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.connect.mongodb.Book;
import com.tutorials.connect.mongodb.MongoDbExample;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.bson.BsonDecimal128;
import org.bson.BsonDocument;
import org.bson.BsonDocumentReader;
import org.bson.BsonDocumentWriter;
import org.bson.codecs.Codec;
import org.bson.codecs.DecoderContext;
import org.bson.codecs.EncoderContext;
import org.bson.conversions.Bson;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link MongoDbExample} that need no server: the POJO codec, filters and the
 * aggregation pipeline rendered to BSON exactly as the driver would send them.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class MongoDbExampleTest {

    private static BsonDocument encode(Book book) {
        BsonDocument doc = new BsonDocument();
        Codec<Book> codec = MongoDbExample.codecs().get(Book.class);
        codec.encode(new BsonDocumentWriter(doc), book, EncoderContext.builder().build());
        return doc;
    }

    @Test
    void pojoCodecStoresBigDecimalAsDecimal128AndReadsItBack() {
        Book book = MongoDbExample.BOOKS.get(1);
        BsonDocument doc = encode(book);
        assertInstanceOf(BsonDecimal128.class, doc.get("price"));
        assertEquals(2017, doc.getInt32("year").getValue());
        Book back = MongoDbExample.codecs().get(Book.class).decode(new BsonDocumentReader(doc), DecoderContext.builder().build());
        assertEquals(book, back);
    }

    @Test
    void pojoCodecIgnoresTheServerGeneratedId() {
        BsonDocument doc = encode(MongoDbExample.BOOKS.get(0));
        doc.put("_id", new org.bson.BsonObjectId());
        Book back = MongoDbExample.codecs().get(Book.class).decode(new BsonDocumentReader(doc), DecoderContext.builder().build());
        assertEquals(MongoDbExample.BOOKS.get(0), back);
    }

    @Test
    void filtersEqKeepsUserInputAsAValue() {
        Bson filter = MongoDbExample.byTitle(MongoDbExample.INJECTION);
        assertEquals("{\"title\": \"', title: {$ne: null}, $comment: '\"}", MongoDbExample.toJson(filter));
    }

    @Test
    void jsonTextWithInputPastedInBecomesAnOperator() {
        assertEquals("{\"title\": {\"$ne\": null}, \"$comment\": \"\"}", MongoDbExample.unsafeFilter(MongoDbExample.INJECTION).toJson());
    }

    @Test
    void regexInputIsQuoted() {
        String json = MongoDbExample.toJson(MongoDbExample.authorStartsWith(".*"));
        assertTrue(json.contains("^\\\\Q.*\\\\E"), json); // \Q...\E: the dot and star are literal
    }

    @Test
    void decadePipelineHasFourStagesInOrder() {
        List<String> stages = MongoDbExample.decadePipeline().stream().map(MongoDbExample::toJson).toList();
        assertEquals(4, stages.size());
        assertTrue(stages.get(0).startsWith("{\"$match\""));
        assertTrue(stages.get(1).contains("\"$mod\": [\"$year\", 10]"));
        assertTrue(stages.get(2).contains("\"$round\": [\"$avgPrice\", 2]"));
        assertEquals("{\"$sort\": {\"decade\": 1}}", stages.get(3));
    }

    @Test
    void urlComesFromTheEnvironment() {
        assertEquals(MongoDbExample.DEFAULT_URL, MongoDbExample.url(Map.of()));
        assertEquals("mongodb://db:27017", MongoDbExample.url(Map.of("MONGODB_URL", "mongodb://db:27017")));
        assertEquals(2, MongoDbExample.settings("mongodb://db:27017", 2, null).getConnectionPoolSettings().getMaxSize());
    }

    @Test
    void onlyDuplicateKeyErrorsAreUniqueViolations() {
        assertFalse(MongoDbExample.isUniqueViolation(new IllegalStateException()));
    }

    @Test
    void booksCompareMoneyByValue() {
        Book a = new Book("1", "t", "a", 2000, new BigDecimal("45.00"));
        Book b = new Book("1", "t", "a", 2000, new BigDecimal("45"));
        assertEquals(a, b);
        assertEquals(a.hashCode(), b.hashCode());
    }
}
