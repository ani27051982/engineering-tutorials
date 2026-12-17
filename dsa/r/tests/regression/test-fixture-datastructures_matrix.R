# Regression: dsa/fixtures/regression/datastructures/matrix.json (function
# cases). Matrix results are R matrices, turned into the fixtures' list of
# rows with matrix_to_rows() before the exact comparison; "error" means the
# call must signal a tutorial_error (invalid matrix or mismatched shapes).
#
# Author: Animesh Kumar Dubey

source(file.path(DSA_R_ROOT, "tests", "ds_fixture_support.R"), local = TRUE)

path <- "datastructures/matrix.json"
ds_replay_functions(path, "add", matrix_add, c("a", "b"), convert = matrix_to_rows)
ds_replay_functions(path, "multiply", matrix_multiply, c("a", "b"), convert = matrix_to_rows)
ds_replay_functions(path, "transpose", matrix_transpose, "a", convert = matrix_to_rows)
ds_replay_functions(path, "rotate_clockwise", matrix_rotate_clockwise, "a", convert = matrix_to_rows)
ds_replay_functions(path, "spiral_order", matrix_spiral_order, "a")
ds_replay_functions(path, "search_sorted", matrix_search_sorted, c("a", "target"))
