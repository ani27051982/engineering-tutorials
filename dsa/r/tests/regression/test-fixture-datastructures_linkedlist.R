# Regression: every case in dsa/fixtures/regression/datastructures/linkedlist.json,
# replayed as an operation script on a fresh LinkedList (see test_fixture_scripts
# and run_ops in tests/helpers.R).
#
# Author: Animesh Kumar Dubey

test_fixture_scripts("datastructures/linkedlist.json", function() LinkedList$new())
