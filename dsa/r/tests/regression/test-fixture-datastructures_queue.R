# Regression: every case in dsa/fixtures/regression/datastructures/queue.json,
# replayed as an operation script on a fresh Queue (see test_fixture_scripts
# and run_ops in tests/helpers.R).

test_fixture_scripts("datastructures/queue.json", function() Queue$new())
