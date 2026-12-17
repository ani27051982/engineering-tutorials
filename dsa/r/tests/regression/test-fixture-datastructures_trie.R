# Regression: dsa/fixtures/regression/datastructures/trie.json, key "cases",
# on a fresh Trie per case with exact comparison.
#
# Author: Animesh Kumar Dubey

source(file.path(DSA_R_ROOT, "tests", "ds_fixture_support.R"), local = TRUE)

ds_replay_scripts("datastructures/trie.json", "cases", function() Trie$new(), label = "trie")
