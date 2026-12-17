// Compiled (and expected to FAIL) by the integration test. Author: Animesh Kumar Dubey
//
// java.base exports java.util (with java.util.List) and java.desktop exports java.awt
// (with java.awt.List). Importing both modules makes the simple name `List` ambiguous, so javac
// reports "reference to List is ambiguous" at the use site below.
import module java.base;
import module java.desktop;

public class Ambiguous {
    List<String> names = new ArrayList<>(); // error: reference to List is ambiguous
}
