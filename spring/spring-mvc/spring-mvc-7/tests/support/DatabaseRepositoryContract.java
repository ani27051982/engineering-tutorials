package support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import javax.sql.DataSource;

import com.tutorials.springmvc7.catalog.Book;
import com.tutorials.springmvc7.catalog.BookStore;
import com.tutorials.springmvc7.database.RepositoryDemo;

import org.junit.jupiter.api.Test;
import org.springframework.aop.support.AopUtils;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * What a database adds to the {@link BookRepositoryContract}, for the jdbc and jpa profiles:
 * constraints, transactions, the stored column values and a fresh schema on every start.
 *
 * @author Animesh Kumar Dubey
 */
public abstract class DatabaseRepositoryContract extends BookRepositoryContract {

    /** @return plain SQL on the same pool, to look at what was really stored */
    private JdbcTemplate sql() {
        return new JdbcTemplate(context.getBean(DataSource.class));
    }

    @Test
    void theUniqueConstraintRejectsADuplicateIsbnSavedDirectly() {
        // Spring translates the vendor error (23505, ORA-00001, 1062, 2627...) into one type.
        repository.save(REFACTORING);
        assertThatThrownBy(() -> repository.save(REFACTORING))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(repository.count()).isEqualTo(6);
    }

    @Test
    void aNullSubtitleIsStoredAsSqlNull() {
        // Books 1, 4 and 5 have no subtitle. (Oracle would turn '' into NULL too, so the
        // service normalising blank to null keeps every database consistent.)
        assertThat(sql().queryForObject("SELECT COUNT(*) FROM books WHERE subtitle IS NULL", Integer.class))
                .isEqualTo(3);
    }

    @Test
    void theGenreIsStoredByNameNotByPosition() {
        // EnumType.ORDINAL would store 0/1 and silently remap rows if the enum were reordered.
        assertThat(sql().queryForObject("SELECT genre FROM books WHERE id = 4", String.class)).isEqualTo("FICTION");
    }

    @Test
    void theRepositoryBeanIsATransactionalProxy() {
        // @Transactional works through a proxy: calls from OUTSIDE go through it.
        assertThat(AopUtils.isAopProxy(repository)).isTrue();
    }

    @Test
    void everyStartRecreatesTheTableSoIdsBeginAtOneAgain() {
        repository.save(REFACTORING);
        context.close();
        try (AnnotationConfigApplicationContext again = RepositoryDemo.start(profile(), database())) {
            assertThat(again.getBean(BookStore.class).findAll())
                    .extracting(Book::id).containsExactly(1L, 2L, 3L, 4L, 5L);
        }
    }
}
