# Regression: dsa/fixtures/regression/datastructures/hashtable.json.
# Both keys hold the same scripts; "chaining" runs on ChainingHashTable and
# "linearprobing" on LinearProbingHashTable (capacities included).
#
# Author: Animesh Kumar Dubey

source(file.path(DSA_R_ROOT, "tests", "ds_fixture_support.R"), local = TRUE)

ds_replay_scripts("datastructures/hashtable.json", "chaining", function() ChainingHashTable$new(),
                  label = "chaining hash table")
ds_replay_scripts("datastructures/hashtable.json", "linearprobing", function() LinearProbingHashTable$new(),
                  label = "linear probing hash table")
