/**
 * Sample for JEP 318 (Epsilon GC, Java 11): allocates short-lived garbage on purpose.
 *
 * <p>With a normal collector (G1) the garbage is reclaimed and the program finishes. With
 * Epsilon, the "no-op" collector, memory is handed out but never reclaimed, so the same program
 * dies with OutOfMemoryError once the heap is used up. Launched by the java-11 examples as
 * {@code java -Xmx64m [GC flags] samples/gc/AllocateGarbage.java 256}.
 *
 * @author Animesh Kumar Dubey
 */
public class AllocateGarbage {

    /** Allocates args[0] megabytes in 1 MB chunks, keeping none of them alive. */
    public static void main(String[] args) {
        int megabytes = Integer.parseInt(args[0]);
        long checksum = 0;
        for (int i = 0; i < megabytes; i++) {
            byte[] chunk = new byte[1024 * 1024]; // garbage as soon as the loop iteration ends
            chunk[i % chunk.length] = 1;
            checksum += chunk[i % chunk.length]; // use the array so the JIT cannot drop it
        }
        System.out.println("allocated " + megabytes + " MB, checksum " + checksum);
    }
}
