package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.hibernate5.bootstrapping.BootstrappingLesson;
import com.tutorials.hibernate5.model.Author;
import com.tutorials.hibernate5.support.Db;
import java.util.List;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for lesson 1: both bootstrap styles, schema validation and DB selection.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class BootstrappingLessonTest {

    private static final List<String> ENTITIES = List.of("Author", "Book", "BookDetail", "Publisher", "Tag");

    /** hibernate.cfg.xml lists the five entities and the factory works end to end. */
    @Test
    void xmlConfigurationBuildsAWorkingFactory() {
        try (SessionFactory factory = BootstrappingLesson.fromXml(Db.current())) {
            assertEquals(ENTITIES, BootstrappingLesson.entityNames(factory));
            assertEquals("Jane Austen", BootstrappingLesson.roundTrip(factory));
        }
    }

    /** The native bootstrap maps the same entities and picks a dialect without being told. */
    @Test
    void nativeBootstrapBuildsAWorkingFactory() {
        try (SessionFactory factory = BootstrappingLesson.programmatic(Db.current(), "unit_bootstrap", "create-drop")) {
            assertEquals(ENTITIES, BootstrappingLesson.entityNames(factory));
            assertTrue(BootstrappingLesson.dialect(factory).endsWith("Dialect"));
            assertEquals("Jane Austen", BootstrappingLesson.roundTrip(factory));
        }
    }

    /** Hibernate 5.6 resolves the same dialect class the tutorial sets explicitly. */
    @Test
    void resolvedDialectMatchesTheExplicitOne() {
        String explicit = Db.current().dialect();
        assertEquals(explicit.substring(explicit.lastIndexOf('.') + 1),
                BootstrappingLesson.resolvedDialect(Db.current()));
    }

    /** SchemaExport writes the DDL as a script instead of running it. */
    @Test
    void schemaExportWritesTheDdl() {
        List<String> ddl = BootstrappingLesson.ddlScript(Db.current());
        assertTrue(ddl.stream().anyMatch(line -> line.startsWith("create table book ")), ddl.toString());
        assertTrue(ddl.stream().allMatch(line -> line.endsWith(";")), ddl.toString());
    }

    /** Error path: validate refuses a schema without the tables. */
    @Test
    void validateFailsOnAnEmptySchema() {
        String result = BootstrappingLesson.validateEmptySchema(Db.current());
        assertTrue(result.startsWith("SchemaManagementException"), result);
        assertTrue(result.contains("missing"), result);
    }

    /** Database names parse case-insensitively; blank means H2; anything else is an error. */
    @Test
    void parsesDatabaseNames() {
        assertEquals(Db.H2, Db.parse(null));
        assertEquals(Db.H2, Db.parse(" "));
        assertEquals(Db.POSTGRESQL, Db.parse("PostgreSQL"));
        assertEquals(Db.SQLSERVER, Db.parse("sqlserver"));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class, () -> Db.parse("db2"));
    }

    /** Every real database URL points into this module's own namespace. */
    @Test
    void realDatabasesUseTheModuleNamespace() {
        for (Db db : new Db[] {Db.POSTGRESQL, Db.MYSQL, Db.SQLSERVER}) {
            assertTrue(db.url("x").contains(Db.NAMESPACE), db.url("x"));
        }
        assertEquals(Db.NAMESPACE, Db.ORACLE.user());
        assertTrue(Db.H2.url("lesson").startsWith("jdbc:h2:mem:lesson"));
    }

    /** Error path: an Error must roll back too, or the next user of the pooled connection commits the half-done work. */
    @Test
    void errorRollsBackTheTransaction() {
        try (SessionFactory factory = BootstrappingLesson.programmatic(Db.current(), "unit_bootstrap_error", "create-drop")) {
            org.junit.jupiter.api.Assertions.assertThrows(StackOverflowError.class,
                    () -> BootstrappingLesson.inTransaction(factory, session -> {
                        session.persist(new Author("Half done", null));
                        session.flush();
                        throw new StackOverflowError("simulated");
                    }));
            assertEquals("Jane Austen", BootstrappingLesson.roundTrip(factory));
            assertEquals(1L, BootstrappingLesson.<Long>inTransaction(factory,
                    session -> session.createQuery("select count(a) from Author a", Long.class).getSingleResult()));
        }
    }
}
