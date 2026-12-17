package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;

import behavioral.chainofresponsibility.ApprovalResult;
import behavioral.chainofresponsibility.Approver;
import behavioral.iterator.FilterIterator;
import behavioral.iterator.ForwardIterator;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The approval chain walked with the iterator lesson's iterators. The chain only exposes
 * {@code nextHandler()}; collecting the handlers lets a {@link ForwardIterator} and a
 * {@link FilterIterator} walk them, and the first handler the filter yields must be the one the
 * chain itself picks.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class ChainWalkedByIteratorTest {

    private static List<Approver> handlersOf(Approver head) {
        List<Approver> out = new ArrayList<>();
        for (Approver h = head; h != null; h = h.nextHandler()) {
            out.add(h);
        }
        return out;
    }

    @ParameterizedTest
    @ValueSource(longs = {0, 99_999, 100_000, 100_001, 499_999, 500_001, 2_000_000, 2_000_001})
    void filterIteratorFindsTheSameApproverAsTheChain(long amount) {
        Approver head = Approver.defaultChain();
        Iterator<Approver> capable = new FilterIterator<>(new ForwardIterator<>(handlersOf(head)), h -> h.canApprove(amount));
        String expected = capable.hasNext() ? capable.next().name() : ApprovalResult.REJECTED;
        assertEquals(expected, head.approve(amount).approvedBy());
    }

    @Test
    void forwardIteratorReproducesThePathTheChainWalked() {
        Approver head = Approver.defaultChain();
        long amount = 300_000;
        List<String> walked = new ArrayList<>();
        Iterator<Approver> it = new ForwardIterator<>(handlersOf(head));
        while (it.hasNext()) {
            Approver h = it.next();
            walked.add(h.name());
            if (h.canApprove(amount)) {
                break;
            }
        }
        assertEquals(head.approve(amount).path(), walked);
    }

    @Test
    void auditReportListsWhoMaySignEachClaim() {
        Approver head = Approver.defaultChain();
        Map<Long, List<String>> report = new LinkedHashMap<>();
        Iterator<Long> claims = new ForwardIterator<>(List.of(50_000L, 750_000L, 3_000_000L));
        while (claims.hasNext()) {
            long amount = claims.next();
            List<String> signers = new ArrayList<>();
            new FilterIterator<>(new ForwardIterator<>(handlersOf(head)), h -> h.canApprove(amount))
                    .forEachRemaining(h -> signers.add(h.name()));
            report.put(amount, signers);
        }
        assertEquals(Map.of(
                50_000L, List.of("TeamLead", "Manager", "Director"),
                750_000L, List.of("Director"),
                3_000_000L, List.of()), report);
    }
}
