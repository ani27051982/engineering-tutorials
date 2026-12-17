# Regression: every case in dsa/fixtures/regression/datastructures/stack.json,
# replayed as an operation script on a fresh Stack (see test_fixture_scripts
# and run_ops in tests/helpers.R).
#
# Author: Animesh Kumar Dubey

test_fixture_scripts("datastructures/stack.json", function() Stack$new())
