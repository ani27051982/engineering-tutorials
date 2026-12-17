# Regression: dsa/fixtures/regression/datastructures/balancedtree.json.
# Key "avl" on AvlTree, key "redblack" on RedBlackTree. Both compare exact
# shapes (pre-order, and colours for red-black), so these scripts pin down
# every rotation and fix-up case including mirror images.
#
# Author: Animesh Kumar Dubey

source(file.path(DSA_R_ROOT, "tests", "ds_fixture_support.R"), local = TRUE)

ds_replay_scripts("datastructures/balancedtree.json", "avl", function() AvlTree$new(), label = "AVL tree")
ds_replay_scripts("datastructures/balancedtree.json", "redblack", function() RedBlackTree$new(),
                  label = "red-black tree")
