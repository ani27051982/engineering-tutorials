# Regression: dsa/fixtures/regression/datastructures/graph.json, key "cases"
# (args = [n, directed]), replayed against BOTH representations: the two
# classes share one interface, so they must agree on every script.
#
# Author: Animesh Kumar Dubey

source(file.path(DSA_R_ROOT, "tests", "ds_fixture_support.R"), local = TRUE)

ds_replay_scripts("datastructures/graph.json", "cases",
                  function(n, directed) AdjacencyListGraph$new(n, directed), label = "adjacency list graph")
ds_replay_scripts("datastructures/graph.json", "cases",
                  function(n, directed) AdjacencyMatrixGraph$new(n, directed), label = "adjacency matrix graph")
