package shop;

/**
 * Sample source for the Java 20 lint -Xlint:lossy-conversions. It is NOT part of the Maven
 * build: tests/integration/LossyConversionsLintIntegrationTest compiles it with
 * javax.tools.ToolProvider and checks that javac reports exactly the two marked lines.
 *
 * @author Animesh Kumar Dubey
 */
public class Totals {

    /** Adds prices into an int: the compound assignment narrows double to int. */
    public static int total(double[] prices) {
        int total = 0;
        for (double price : prices) {
            total += price; // LOSSY 1: implicit cast from double to int
        }
        return total;
    }

    /** Counts into a byte: the compound assignment narrows int to byte. */
    public static byte bump(byte counter, int step) {
        counter += step; // LOSSY 2: implicit cast from int to byte
        return counter;
    }

    /** Not lossy: long += int widens, so javac says nothing here. */
    public static long widen(long sum, int value) {
        sum += value;
        return sum;
    }
}
