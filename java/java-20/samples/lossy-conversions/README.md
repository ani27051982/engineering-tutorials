# Sample: javac -Xlint:lossy-conversions (Java 20)

Author: Animesh Kumar Dubey

`src/shop/Totals.java` has two compound assignments that narrow silently (marked `LOSSY`)
and one that widens. Compile it by hand to see the new Java 20 lint:

```
javac -Xlint:lossy-conversions -d /tmp/out samples/lossy-conversions/src/shop/Totals.java
```

`tests/integration/LossyConversionsLintIntegrationTest` does the same with
`javax.tools.ToolProvider` and asserts that exactly the two marked lines are reported.
