// Compiled (and expected to FAIL) by tests/integration/preview/SourceLaunchIntegrationTest with
//   javac --enable-preview --release 24 Ambiguous.java
// Module import declarations are a PREVIEW in Java 24 (JEP 494, second preview).
// Author: Animesh Kumar Dubey
//
// java.base exports java.util (with java.util.List) and java.desktop exports java.awt
// (with java.awt.List). Importing both modules makes the simple name `List` ambiguous, so javac
// reports "reference to List is ambiguous" at the use site below.
import module java.base;
import module java.desktop;

public class Ambiguous {
    List<String> names = new ArrayList<>(); // error: reference to List is ambiguous
}
