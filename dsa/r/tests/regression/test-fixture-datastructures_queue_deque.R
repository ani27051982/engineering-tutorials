# Regression: key "deque" of dsa/fixtures/regression/datastructures/queue.json,
# replayed on a fresh Deque per case with exact comparison.
# (Key "cases" stays in test-fixture-datastructures_queue.R.)

source(file.path(DSA_R_ROOT, "tests", "ds_fixture_support.R"), local = TRUE)

ds_replay_scripts("datastructures/queue.json", "deque", function() Deque$new(), label = "deque")
