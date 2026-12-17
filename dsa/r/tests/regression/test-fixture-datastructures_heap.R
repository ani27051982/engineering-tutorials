# Regression: dsa/fixtures/regression/datastructures/heap.json
# (keys minheap, maxheap and priorityqueue), exact comparison.
#
# Author: Animesh Kumar Dubey

source(file.path(DSA_R_ROOT, "tests", "ds_fixture_support.R"), local = TRUE)

ds_replay_scripts("datastructures/heap.json", "minheap", function() MinHeap$new(), label = "min-heap")
ds_replay_scripts("datastructures/heap.json", "maxheap", function() MaxHeap$new(), label = "max-heap")
ds_replay_scripts("datastructures/heap.json", "priorityqueue", function() PriorityQueue$new(),
                  label = "priority queue")
