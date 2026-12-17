# Regression: dsa/fixtures/regression/datastructures/disjointset.json, key
# "cases" (args = [n]). The fixtures compare find() roots, so they check the
# exact union-by-rank rule.
#
# Author: Animesh Kumar Dubey

source(file.path(DSA_R_ROOT, "tests", "ds_fixture_support.R"), local = TRUE)

ds_replay_scripts("datastructures/disjointset.json", "cases", function(n) DisjointSet$new(n),
                  label = "disjoint set")
