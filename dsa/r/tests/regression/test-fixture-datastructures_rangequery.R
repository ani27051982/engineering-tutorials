# Regression: dsa/fixtures/regression/datastructures/rangequery.json, key
# "segmenttree" on SegmentTree and key "fenwicktree" on FenwickTree
# (args = [values]).
#
# Author: Animesh Kumar Dubey

source(file.path(DSA_R_ROOT, "tests", "ds_fixture_support.R"), local = TRUE)

ds_replay_scripts("datastructures/rangequery.json", "segmenttree", function(values) SegmentTree$new(values),
                  label = "segment tree")
ds_replay_scripts("datastructures/rangequery.json", "fenwicktree", function(values) FenwickTree$new(values),
                  label = "fenwick tree")
