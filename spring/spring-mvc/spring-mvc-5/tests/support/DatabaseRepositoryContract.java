package support;

import com.tutorials.springmvc5.catalog.Book;
import com.tutorials.springmvc5.catalog.BookNotFoundException;
import com.tutorials.springmvc5.catalog.BookRepository;
import com.tutorials.springmvc5.database.RepositoryDemo;
import org.junit.jupiter.api.Test;
import org.springframework.aop.support.AopUtils;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.dao.DataIntegrityViolationException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * What a database adds to the {@link BookRepositoryContract}, for the jdbc and jpa profiles:
 * constraints, transactions, database-owned ids and a fresh schema on every start.
 *
 * @author Animesh Kumar Dubey
 */
public abstract class DatabaseRepositoryContract extends BookRepositoryContract {

    @Test
    void theUniqueConstraintRejectsADuplicateIsbnSavedDirectly() {
        // Spring translates the vendor error (23505, ORA-00001, 1062, 2627...) into one type.
        assertThatThrownBy(() -> repository.save(Book.unsaved("Copy", "X", "9780134685991", 2020)))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(repository.findAll()).hasSize(3);
    }

    @Test
    void aFailedUpdateIsRolledBackAndLeavesTheRowUnchanged() {
        Book before = repository.findById(1).get();
        // Book 1 takes book 2's ISBN: the database refuses, the transaction rolls back.
        assertThatThrownBy(() -> repository.save(new Book(1L, "Changed", "Changed", "9780321349606", 2000)))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(repository.findById(1)).contains(before);
    }

    @Test
    void savingAnIdTheDatabaseNeverAssignedIsNotFound() {
        assertThatThrownBy(() -> repository.save(new Book(42L, "T", "A", "9780201633610", 1994)))
                .isInstanceOf(BookNotFoundException.class);
    }

    @Test
    void textInAnyScriptSurvivesUpToTheLongestTitleTheApiAccepts() {
        // 200 characters (BookRequest's limit) of Cyrillic are 400 bytes, and Japanese is outside
        // every one-byte code page: a VARCHAR counted in bytes or in a code page loses the text.
        StringBuilder title = new StringBuilder("\u0412\u043e\u0439\u043d\u0430 \u0438 \u043c\u0438\u0440, "); // "War and Peace, "
        while (title.length() < 200) {
            title.append('\u0436');
        }
        Book saved = repository.save(Book.unsaved(title.toString(), "\u6751\u4e0a\u6625\u6a39", "9780140447934", 1869));
        assertThat(repository.findById(saved.getId())).contains(saved);
    }

    @Test
    void theRepositoryBeanIsATransactionalProxy() {
        // @Transactional works through a proxy: calls from OUTSIDE go through it.
        assertThat(AopUtils.isAopProxy(repository)).isTrue();
    }

    @Test
    void everyStartRecreatesTheTableSoIdsBeginAtOneAgain() {
        repository.save(Book.unsaved("Design Patterns", "Erich Gamma", "9780201633610", 1994));
        context.close();
        try (AnnotationConfigApplicationContext again = RepositoryDemo.start(profile(), database())) {
            assertThat(again.getBean(BookRepository.class).findAll())
                    .extracting(Book::getId).containsExactly(1L, 2L, 3L);
        }
    }
}
