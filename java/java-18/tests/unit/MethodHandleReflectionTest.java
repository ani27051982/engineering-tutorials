package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java18.corereflection.MethodHandleReflection;
import com.tutorials.java18.corereflection.MethodHandleReflection.Account;
import java.lang.reflect.Method;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link MethodHandleReflection} (JEP 416): the reflection API keeps every
 * contract after the reimplementation, including its error paths.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class MethodHandleReflectionTest {

    @Test
    void constructorNewInstanceCreatesObject() throws Exception {
        assertEquals(42, MethodHandleReflection.construct(42).balance());
    }

    @Test
    void methodInvokeUnboxesArgumentsAndBoxesResult() throws Exception {
        Account account = MethodHandleReflection.construct(10);
        assertEquals(15, MethodHandleReflection.depositReflectively(account, 5));
    }

    @Test
    void privateFieldIsReadableAfterSetAccessible() throws Exception {
        Account account = MethodHandleReflection.construct(7);
        assertEquals(7, MethodHandleReflection.readPrivateBalance(account));
    }

    @Test
    void exceptionFromTargetIsWrappedInInvocationTargetException() throws Exception {
        String result = MethodHandleReflection.describeFailure(MethodHandleReflection.construct(0), 0);
        assertTrue(result.startsWith("InvocationTargetException caused by IllegalArgumentException"), result);
    }

    @Test
    void wrongArgumentTypeIsIllegalArgumentException() throws Exception {
        Method deposit = Account.class.getMethod("deposit", long.class);
        Account account = MethodHandleReflection.construct(0);
        assertThrows(IllegalArgumentException.class, () -> deposit.invoke(account, "ten"));
    }

    @Test
    void nullReceiverForInstanceMethodIsNullPointerException() throws Exception {
        Method deposit = Account.class.getMethod("deposit", long.class);
        assertThrows(NullPointerException.class, () -> deposit.invoke(null, 1L));
    }

    @Test
    void unknownMethodIsNoSuchMethodException() {
        assertThrows(NoSuchMethodException.class, () -> Account.class.getMethod("withdraw", long.class));
    }

    @Test
    void manyCallsGiveTheSameResultAsDirectCalls() throws Exception {
        assertEquals(500, MethodHandleReflection.invokeRepeatedly(500));
    }

    /** The test JVM starts without -Djdk.reflect.useDirectMethodHandle, so the new implementation is used. */
    @Test
    void theImplementationSwitchIsNotSetByDefault() {
        assertNull(MethodHandleReflection.implementationSwitch());
    }
}
