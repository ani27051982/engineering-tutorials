// Package containerwithmostwater solves "container with most water" with two
// pointers moving towards each other.
//
// Author: Animesh Kumar Dubey
package containerwithmostwater

// MaxArea returns the most water two lines can hold: heights[i] is a vertical
// line at x = i, and lines i < j with the x-axis hold
// (j - i) * min(heights[i], heights[j]).
//
// Start with the widest container. Moving the TALLER line inward can never
// help (width shrinks and the height is still capped by the shorter line),
// so always move the shorter one.
//
// The area is kept in int (64-bit), so it wraps around for heights near its limits.
//
// Complexity: O(n) time, O(1) space.
func MaxArea(heights []int) int {
	i, j, best := 0, len(heights)-1, 0
	for i < j {
		best = max(best, (j-i)*min(heights[i], heights[j]))
		if heights[i] < heights[j] {
			i++
		} else {
			j--
		}
	}
	return best
}
