# Regression: key "doubly" of dsa/fixtures/regression/datastructures/linkedlist.json,
# replayed on a fresh DoublyLinkedList per case with exact comparison.
# (Key "cases" stays in test-fixture-datastructures_linkedlist.R.)
#
# Author: Animesh Kumar Dubey

source(file.path(DSA_R_ROOT, "tests", "ds_fixture_support.R"), local = TRUE)

ds_replay_scripts("datastructures/linkedlist.json", "doubly", function() DoublyLinkedList$new(),
                  label = "doubly linked list")
