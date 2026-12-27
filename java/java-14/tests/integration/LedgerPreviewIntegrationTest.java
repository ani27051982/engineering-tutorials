package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.tutorials.java14.serial.SerialAnnotationExample;
import java.io.Serializable;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * PREVIEW scenario for Java 14: a tiny bank ledger built from all three previews of the release,
 * together with standard switch expressions.
 *
 * <ul>
 *   <li><b>Records</b> (JEP 359) model the transactions: immutable, value-based, validated in a
 *       compact constructor, and serializable (records serialize through their canonical
 *       constructor);</li>
 *   <li><b>instanceof patterns</b> (JEP 305) apply each transaction to the balance;</li>
 *   <li><b>text blocks</b> with {@code \s} (JEP 368) produce a fixed-width statement;</li>
 *   <li>a standard <b>switch expression</b> names each transaction kind.</li>
 * </ul>
 * This class compiles only on JDK 14 with {@code --enable-preview} (set in the pom for tests too).
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class LedgerPreviewIntegrationTest {

    /** Money paid in. */
    record Deposit(String account, long cents) implements Serializable {
        /** Amounts must be positive (in Java 14 an explicit canonical constructor must be public). */
        public Deposit {
            if (cents <= 0) {
                throw new IllegalArgumentException("deposit must be positive");
            }
        }
    }

    /** Money paid out. */
    record Withdrawal(String account, long cents) implements Serializable {
    }

    /** A fee charged by the bank, in basis points of the current balance. */
    record Fee(int basisPoints) implements Serializable {
    }

    /** Applies one transaction; the pattern both tests the type and binds the record. */
    static long apply(long balance, Object transaction) {
        if (transaction instanceof Deposit d) {
            return balance + d.cents();
        } else if (transaction instanceof Withdrawal w && w.cents() <= balance) {
            return balance - w.cents();
        } else if (transaction instanceof Withdrawal overdraft) {
            throw new IllegalStateException("insufficient funds for " + overdraft);
        } else if (transaction instanceof Fee f) {
            return balance - balance * f.basisPoints() / 10_000;
        }
        throw new IllegalArgumentException("unknown transaction " + transaction);
    }

    /** A short code per kind, with a standard switch expression on the simple class name. */
    static String code(Object transaction) {
        return switch (transaction.getClass().getSimpleName()) {
            case "Deposit" -> "DEP";
            case "Withdrawal" -> "WDR";
            case "Fee" -> "FEE";
            default -> "???";
        };
    }

    /**
     * Statement header as a text block: the rows are 13 characters wide ("%-4s %8d"), and \s keeps
     * the header line padded to the same width (a plain trailing space would be stripped).
     */
    static final String HEADER = """
            CODE BALANCE\s
            -------------
            """;

    /** Runs the ledger and renders the statement. */
    static String statement(List<Object> transactions) {
        StringBuilder text = new StringBuilder(HEADER);
        long balance = 0;
        for (Object transaction : transactions) {
            balance = apply(balance, transaction);
            text.append(String.format(Locale.ROOT, "%-4s %8d%n", code(transaction), balance).replace(System.lineSeparator(), "\n"));
        }
        return text.toString();
    }

    /** The full statement for a normal month. */
    @Test
    void monthlyStatement() {
        String expected = """
                CODE BALANCE\s
                -------------
                DEP     10000
                WDR      7500
                FEE      7425
                DEP      7500
                """;
        assertEquals(expected, statement(List.of(new Deposit("A", 10_000), new Withdrawal("A", 2_500), new Fee(100),
                new Deposit("A", 75))));
        assertEquals(13, HEADER.lines().findFirst().orElseThrow().length());
    }

    /** The guarded pattern routes an overdraft to the error branch. */
    @Test
    void overdraftIsRejected() {
        assertThrows(IllegalStateException.class, () -> statement(List.of(new Deposit("A", 100), new Withdrawal("A", 101))));
        assertThrows(IllegalArgumentException.class, () -> new Deposit("A", 0));
    }

    /** Records round-trip through serialization and stay equal by value. */
    @Test
    void recordsSerialize() {
        Deposit deposit = new Deposit("A", 500);
        assertEquals(deposit, SerialAnnotationExample.roundTrip(deposit));
        assertEquals(new Fee(25), SerialAnnotationExample.roundTrip(new Fee(25)));
    }
}
