package regression;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;

import com.tutorials.springboot4.SpringBoot4TutorialApplication;
import com.tutorials.springboot4.catalog.BookRepository;
import com.tutorials.springboot4.databases.BookJdbcClientRepository;
import com.tutorials.springboot4.databases.BookJdbcTemplateRepository;
import com.tutorials.springboot4.databases.DatabaseDemo;

import jakarta.persistence.EntityManagerFactory;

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
@SpringBootTest(classes = SpringBoot4TutorialApplication.class, webEnvironment = SpringBootTest.WebEnvironment.NONE)
class DatabaseDemoGoldenTest {

    @Autowired
    private BookRepository jpa;

    @Autowired
    private BookJdbcClientRepository jdbcClient;

    @Autowired
    private BookJdbcTemplateRepository jdbcTemplate;

    @Autowired
    private EntityManagerFactory entityManagerFactory;

    @Test
    void demoOutputOnH2() {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        new DatabaseDemo(jpa, jdbcClient, jdbcTemplate, entityManagerFactory).demo(new PrintStream(bytes, true, StandardCharsets.UTF_8));

        Golden.assertMatches("database-demo.txt", bytes.toString(StandardCharsets.UTF_8));
    }
}
