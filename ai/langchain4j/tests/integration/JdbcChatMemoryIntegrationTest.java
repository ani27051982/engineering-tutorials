package integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import com.tutorials.langchain4j.fakes.FakeChatModel;
import com.tutorials.langchain4j.lesson05_chatmemory.ChatMemoryBasics;
import com.tutorials.langchain4j.lesson05_chatmemory.JdbcChatMemoryStore;
import com.tutorials.langchain4j.support.PostgresUrl;

import dev.langchain4j.data.message.SystemMessage;

import support.Pg;

/**
 * Lesson 05's custom JDBC store against real Postgres: memory survives a "restart" (a new service
 * over the same table), stays per user, and can be deleted.
 *
 * <p>Author: Animesh Kumar Dubey
 */
@Tag("integration")
class JdbcChatMemoryIntegrationTest {

    private final FakeChatModel model = ChatMemoryBasics.model();
    private PostgresUrl url;
    private JdbcChatMemoryStore store;

    @BeforeEach
    void createTable() {
        url = Pg.urlOrSkip();
        store = new JdbcChatMemoryStore(url.dataSource(), Pg.tableName("memory")).createTable();
    }

    @AfterEach
    void dropTable() {
        if (store != null) {
            store.dropTable();
        }
    }

    private ChatMemoryBasics.MultiUserAssistant service() {
        return ChatMemoryBasics.multiUser(model, ChatMemoryBasics.provider(store, 20));
    }

    @Test
    void memoryOutlivesTheServiceInstance() {
        service().chat("ana", "My name is Ana");
        assertThat(service().chat("ana", "What is my name?")).isEqualTo("Your name is Ana.");
        assertThat(store.getMessages("ana")).hasSize(5).first().isInstanceOf(SystemMessage.class);
    }

    @Test
    void usersDoNotSeeEachOther() {
        service().chat("ana", "My name is Ana");
        service().chat("ben", "My name is Ben");
        assertThat(service().chat("ben", "What is my name?")).isEqualTo("Your name is Ben.");
        assertThat(store.getMessages("carla")).isEmpty();
    }

    @Test
    void deletingForgets() {
        service().chat("ana", "My name is Ana");
        store.deleteMessages("ana");
        assertThat(service().chat("ana", "What is my name?")).isEqualTo("I do not know your name yet.");
    }

    @Test
    void tableNamesAreValidatedBecauseTheyAreConcatenatedIntoSql() {
        assertThatThrownBy(() -> new JdbcChatMemoryStore(url.dataSource(), "x; DROP TABLE users"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
