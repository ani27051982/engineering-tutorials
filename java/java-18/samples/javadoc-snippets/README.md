# Sample: `@snippet` in Javadoc (JEP 413, Java 18)

Author: Animesh Kumar Dubey

A tiny library whose API docs use the Java 18 `@snippet` tag in both forms:

* `src/com/example/shop/PriceCalculator.java`: an **inline** snippet with `@highlight`
  and an **external** snippet that shows only the `checkout` region of a real file.
* `src/com/example/shop/snippet-files/CheckoutExample.java`: the external snippet file. It is
  ordinary Java, so it can be compiled and run (the integration test does both), which keeps the
  documentation honest. `// @start region=...` / `// @end` mark the part to show,
  `// @replace` swaps text in the rendered docs, `// @link` turns a name into a link.

Generate the docs yourself (JDK 18+):

```
javadoc -d /tmp/shop-docs -sourcepath samples/javadoc-snippets/src com.example.shop
```

then open `/tmp/shop-docs/com/example/shop/PriceCalculator.html`.
