package com.tutorials.springmvc7.registrar;

import com.tutorials.springmvc7.catalog.BookService;

import org.springframework.beans.factory.BeanRegistrar;
import org.springframework.beans.factory.BeanRegistry;
import org.springframework.core.env.Environment;

/**
 * Registers the export beans with code instead of annotations: Spring 7's {@link BeanRegistrar}.
 *
 * <p>When is this better than {@code @Bean} methods? When the SET of beans depends on logic:
 * loops, conditions on the environment, a bean per entry of a list. A {@code @Bean} method always
 * produces exactly one bean; a registrar can produce zero, one or many, each with its own name,
 * scope and supplier. It is also friendly to AOT/native compilation (no reflection needed to
 * call it).
 *
 * <p>Rules worth remembering:
 * <ul>
 *   <li>A registrar is not a component: it needs a no-arg constructor, gets no injection, and must
 *       be brought in with {@code @Import} (see {@code CatalogConfig}). Declaring it as a
 *       {@code @Bean} would NOT run {@link #register}.</li>
 *   <li>Dependencies are looked up lazily in the supplier through the {@code SupplierContext},
 *       when the bean is actually created.</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
public class ExportersRegistrar implements BeanRegistrar {

    /** Name of the optional Markdown exporter bean. */
    public static final String MARKDOWN_BEAN = "markdownExporter";

    /**
     * Called once while the context reads its configuration.
     *
     * @param registry where beans are registered
     * @param env      the environment, for decisions such as "is Markdown enabled?"
     */
    @Override
    public void register(BeanRegistry registry, Environment env) {
        // 1) Always available: CSV. The simplest form, Spring instantiates the class itself.
        registry.registerBean("csvExporter", CsvExporter.class);

        // 2) Optional: Markdown, only when catalog.export.markdown is true. The supplier passes a
        //    constructor argument, something an annotation-scanned class could not receive this way.
        if (env.getProperty("catalog.export.markdown", Boolean.class, true)) {
            registry.registerBean(MARKDOWN_BEAN, MarkdownExporter.class, spec -> spec
                    .description("Markdown export, switchable with catalog.export.markdown")
                    .supplier(context -> new MarkdownExporter("Book catalogue")));
        }

        // 3) The service that uses them: its dependencies come from the SupplierContext, resolved
        //    when the bean is created (after every registrar and @Bean method has been read).
        registry.registerBean("exportService", ExportService.class, spec -> spec
                .supplier(context -> new ExportService(
                        context.bean(BookService.class),
                        context.beanProvider(BookExporter.class).orderedStream().toList())));
    }
}
