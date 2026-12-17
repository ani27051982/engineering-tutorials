package regression;

import com.tutorials.springboot2.SpringBoot2TutorialApplication;
import com.tutorials.springboot2.catalog.BookRepository;
import com.tutorials.springboot2.databases.BookJdbcRepository;
import com.tutorials.springboot2.databases.DatabaseDemo;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import javax.persistence.EntityManagerFactory;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import support.Golden;

/**
 * Pins every line {@link DatabaseDemo} prints on H2 to {@code golden/database-demo.txt}.
 * {@code PersistenceOnDatabaseTest} compares the same file, minus the two lines that name the
 * database, on PostgreSQL, MySQL, Oracle and SQL Server.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
@SpringBootTest(classes = SpringBoot2TutorialApplication.class, webEnvironment = SpringBootTest.WebEnvironment.NONE)
class DatabaseDemoGoldenTest {

    @Autowired
    private BookRepository jpa;

    @Autowired
    private BookJdbcRepository jdbc;

    @Autowired
    private EntityManagerFactory entityManagerFactory;

    @Test
    void demoOutputOnH2() throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        new DatabaseDemo(jpa, jdbc, entityManagerFactory).demo(new PrintStream(bytes, true, "UTF-8"));

        Golden.assertText("database-demo.txt", new String(bytes.toByteArray(), StandardCharsets.UTF_8));
    }
}
