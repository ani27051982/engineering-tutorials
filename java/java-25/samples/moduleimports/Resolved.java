// Compiled (and expected to SUCCEED) by the integration test. Author: Animesh Kumar Dubey
//
// Same two module imports as Ambiguous.java, plus a single-type import. A single-type import
// shadows every module import, so `List` now unambiguously means java.util.List.
import module java.base;
import module java.desktop;
import java.util.List;

public class Resolved {
    List<String> names = new ArrayList<>();      // java.util.List, thanks to the single-type import
    Point origin = new Point(0, 0);              // java.awt.Point, still from the java.desktop import
}
