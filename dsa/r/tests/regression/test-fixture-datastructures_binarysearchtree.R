# Regression: every case in dsa/fixtures/regression/datastructures/binarysearchtree.json,
# replayed as an operation script on a fresh BinarySearchTree (see test_fixture_scripts
# and run_ops in tests/helpers.R).
#
# Author: Animesh Kumar Dubey

test_fixture_scripts("datastructures/binarysearchtree.json", function() BinarySearchTree$new())
