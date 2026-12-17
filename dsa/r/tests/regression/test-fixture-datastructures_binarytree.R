# Regression: dsa/fixtures/regression/datastructures/binarytree.json.
# Key "cases": op scripts on BinaryTree$new(level_order).
# Key "from_level_order": the constructor round trip; "expected" is
# to_level_order() of the built tree, or "error" for an invalid list.
#
# Author: Animesh Kumar Dubey

source(file.path(DSA_R_ROOT, "tests", "ds_fixture_support.R"), local = TRUE)

ds_replay_scripts("datastructures/binarytree.json", "cases",
                  function(level_order) BinaryTree$new(level_order), label = "binary tree")
ds_replay_functions("datastructures/binarytree.json", "from_level_order",
                    function(level_order) BinaryTree$new(level_order)$to_level_order(),
                    fields = "level_order", label = "binary tree from_level_order")
