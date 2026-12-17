package unit.algorithms.twopointers.containerwithmostwater;

import algorithms.twopointers.containerwithmostwater.ContainerWithMostWater;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Unit tests for {@link ContainerWithMostWater}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ContainerWithMostWaterTest {

    @Test
    void maxArea() {
        assertEquals(49, ContainerWithMostWater.maxArea(List.of(1, 8, 6, 2, 5, 4, 8, 3, 7)));
        assertEquals(16, ContainerWithMostWater.maxArea(List.of(4, 3, 2, 1, 4)));
        assertEquals(0, ContainerWithMostWater.maxArea(List.of(2)));
        assertEquals(0, ContainerWithMostWater.maxArea(List.of()));
    }

    @Test
    void maxAreaDoesNotOverflow() {
        assertEquals(2L * Integer.MAX_VALUE, ContainerWithMostWater.maxArea(
                List.of(Integer.MAX_VALUE, 0, Integer.MAX_VALUE)));
    }
}
