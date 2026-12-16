package rabinkarp_test

import (
	"fmt"

	"tutorials/dsa/algorithms/stringmatching/rabinkarp"
)

// Example: "cavsow" and "wxuuev" share a hash, so only verification tells
// the real match from the two false candidates.
func Example() {
	fmt.Println(rabinkarp.RabinKarpHash("cavsow") == rabinkarp.RabinKarpHash("wxuuev"))
	fmt.Println(rabinkarp.RabinKarpCandidates("cavsowwxuuevcavsow", "wxuuev"))
	fmt.Println(rabinkarp.RabinKarpSearch("cavsowwxuuevcavsow", "wxuuev"))
	// Output:
	// true
	// [0 6 12] <nil>
	// [6] <nil>
}
