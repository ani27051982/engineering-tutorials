# Regression: key "circular" of dsa/fixtures/regression/datastructures/linkedlist.json,
# replayed on a fresh CircularLinkedList per case with exact comparison.
#
# Author: Animesh Kumar Dubey

source(file.path(DSA_R_ROOT, "tests", "ds_fixture_support.R"), local = TRUE)

ds_replay_scripts("datastructures/linkedlist.json", "circular", function() CircularLinkedList$new(),
                  label = "circular linked list")
