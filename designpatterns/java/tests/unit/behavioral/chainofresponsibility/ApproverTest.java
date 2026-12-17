package unit.behavioral.chainofresponsibility;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import behavioral.chainofresponsibility.ApprovalResult;
import behavioral.chainofresponsibility.Approver;
import behavioral.chainofresponsibility.Director;
import behavioral.chainofresponsibility.Manager;
import behavioral.chainofresponsibility.TeamLead;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Unit tests for Approver.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ApproverTest {

    @Test
    void defaultChainOrderAndLimits() {
        List<String> names = new ArrayList<>();
        List<Long> limits = new ArrayList<>();
        for (Approver h = Approver.defaultChain(); h != null; h = h.nextHandler()) {
            names.add(h.name());
            limits.add(h.limitCents());
        }
        assertEquals(List.of("TeamLead", "Manager", "Director"), names);
        assertEquals(List.of(100_000L, 500_000L, 2_000_000L), limits);
    }

    @ParameterizedTest
    @CsvSource({
        "0, TeamLead, TeamLead",
        "100000, TeamLead, TeamLead",
        "100001, Manager, TeamLead>Manager",
        "500000, Manager, TeamLead>Manager",
        "2000000, Director, TeamLead>Manager>Director",
    })
    void eachHandlerApprovesWithinItsInclusiveLimit(long amount, String approver, String path) {
        ApprovalResult result = Approver.defaultChain().approve(amount);
        assertEquals(approver, result.approvedBy());
        assertEquals(List.of(path.split(">")), result.path());
        assertTrue(result.approved());
    }

    @Test
    void overEveryLimitIsRejectedWithFullPath() {
        ApprovalResult result = Approver.defaultChain().approve(2_000_001);
        assertEquals(ApprovalResult.REJECTED, result.approvedBy());
        assertEquals(List.of("TeamLead", "Manager", "Director"), result.path());
        assertFalse(result.approved());
    }

    @Test
    void negativeAmountIsAnError() {
        assertThrows(IllegalArgumentException.class, () -> Approver.defaultChain().approve(-1));
        assertThrows(IllegalArgumentException.class, () -> new Director().approve(-500));
    }

    @Test
    void walkCanStartInTheMiddleOfTheChain() {
        Approver head = new TeamLead();
        Approver manager = head.setNext(new Manager());
        manager.setNext(new Director());
        assertEquals(List.of("Manager"), manager.approve(50).path());
    }

    @Test
    void singleHandlerRejectsAboveItsLimit() {
        ApprovalResult result = new TeamLead().approve(100_001);
        assertEquals(ApprovalResult.REJECTED, result.approvedBy());
        assertEquals(List.of("TeamLead"), result.path());
    }

    @Test
    void setNextReturnsTheSuccessor() {
        Director director = new Director();
        assertSame(director, new TeamLead().setNext(new Manager()).setNext(director));
    }

    @Test
    void oneHandlerCanOverrideItsRule() {
        Approver frozenManager = new Manager() {
            @Override
            public boolean canApprove(long amountCents) {
                return false;
            }
        };
        Approver head = new TeamLead();
        head.setNext(frozenManager).setNext(new Director());
        assertEquals("Director", head.approve(200_000).approvedBy());
    }

    @Test
    void resultPathIsImmutable() {
        ApprovalResult result = Approver.defaultChain().approve(1);
        assertThrows(UnsupportedOperationException.class, () -> result.path().add("x"));
    }
}
