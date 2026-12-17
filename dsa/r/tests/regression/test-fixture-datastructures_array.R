# Regression: every case in dsa/fixtures/regression/datastructures/array.json,
# replayed as an operation script on a fresh DynamicArray (see test_fixture_scripts
# and run_ops in tests/helpers.R).
#
# Author: Animesh Kumar Dubey

test_fixture_scripts("datastructures/array.json", function() DynamicArray$new())
