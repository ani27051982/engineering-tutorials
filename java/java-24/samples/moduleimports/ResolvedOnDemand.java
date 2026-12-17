// Compiled (and expected to SUCCEED) by tests/integration/preview/SourceLaunchIntegrationTest
// with javac --enable-preview --release 24 ResolvedOnDemand.java (JEP 494, PREVIEW in Java 24).
// Author: Animesh Kumar Dubey
//
// New in the second preview (Java 24): an ordinary on-demand import such as `import java.util.*;`
// also shadows module imports. In the first preview (Java 23) only a single-type import did.
// So `List` here means java.util.List even though java.desktop also exports java.awt.List.
import module java.base;
import module java.desktop;
import java.util.*;

public class ResolvedOnDemand {
    List<String> names = new ArrayList<>();      // java.util.List: the on-demand import wins
}
