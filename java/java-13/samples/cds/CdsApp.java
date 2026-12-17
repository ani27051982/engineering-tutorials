import java.util.List;
import java.util.stream.Collectors;

/**
 * Sample for JEP 350 (dynamic CDS archives, Java 13): a tiny application whose classes get
 * archived when it exits.
 *
 * <p>The java-13 integration test compiles this file, packs it into a jar (CDS only archives
 * classes loaded from jar files, not from directories), runs it once with
 * {@code -XX:ArchiveClassesAtExit=app.jsa} and then again with {@code -XX:SharedArchiveFile=app.jsa},
 * checking that the second run loads CdsApp from the shared archive.
 *
 * @author Animesh Kumar Dubey
 */
public class CdsApp {

    /** Prints a line built with a stream, so a few JDK classes are used too. */
    public static void main(String[] args) {
        List<String> words = List.of("dynamic", "cds", "archive");
        System.out.println(words.stream().map(String::toUpperCase).collect(Collectors.joining(" ")));
    }
}
