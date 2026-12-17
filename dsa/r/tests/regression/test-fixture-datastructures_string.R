# Regression: dsa/fixtures/regression/datastructures/string.json.
# Key "builder": op scripts on StringBuilder. The other keys are function
# cases for reverse_words, is_anagram, rle_encode, rle_decode and
# longest_common_prefix ("error" = must signal a tutorial_error).
#
# Author: Animesh Kumar Dubey

source(file.path(DSA_R_ROOT, "tests", "ds_fixture_support.R"), local = TRUE)

path <- "datastructures/string.json"
ds_replay_scripts(path, "builder", function() StringBuilder$new(), label = "string builder")
ds_replay_functions(path, "reverse_words", reverse_words, "s")
ds_replay_functions(path, "is_anagram", is_anagram, c("a", "b"))
ds_replay_functions(path, "rle_encode", rle_encode, "s")
ds_replay_functions(path, "rle_decode", rle_decode, "s")
ds_replay_functions(path, "longest_common_prefix", longest_common_prefix, "strings")
