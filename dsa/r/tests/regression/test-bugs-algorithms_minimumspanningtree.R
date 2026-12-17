# Regression: named tests for minimum spanning tree bugs that are easy to reintroduce.
# Each test name says which bug it guards against.
#
# Author: Animesh Kumar Dubey

mst_fixture <- read_fixture("algorithms/minimumspanningtree.json")
core_mst_bug_case <- function(name) Filter(function(case) identical(case$name, name), mst_fixture$mst)[[1]]
core_mst_bug_edges <- function(edges) lapply(edges, function(e) as.numeric(unlist(e)))
core_mst_bug_total <- function(edges) sum(vapply(edges, function(e) e[[3]], numeric(1)))

test_that("kruskal_unstable_sort_on_ties", {
  case <- core_mst_bug_case("ties keep input order in kruskal")
  expect_equal(core_mst_bug_edges(kruskal(case$n, case$edges)), core_mst_bug_edges(case$kruskal_edges))
})

test_that("prim_only_spans_component_of_vertex_zero", {
  case <- core_mst_bug_case("disconnected gives a forest")
  chosen <- prim(case$n, case$edges)
  expect_length(chosen, case$edge_count)
  expect_equal(core_mst_bug_total(chosen), case$total_weight)
})

test_that("mst_accepts_negative_self_loop", {
  case <- core_mst_bug_case("self-loop ignored")
  expect_equal(core_mst_bug_total(kruskal(case$n, case$edges)), case$total_weight)
  expect_equal(core_mst_bug_total(prim(case$n, case$edges)), case$total_weight)
})

test_that("prim_without_stale_entry_check_adds_vertex_twice", {
  for (name in c("parallel edges keep the cheapest", "cheapest edge first found late by prim")) {
    case <- core_mst_bug_case(name)
    chosen <- prim(case$n, case$edges)
    expect_length(chosen, case$edge_count)
    expect_equal(core_mst_bug_total(chosen), case$total_weight, label = name)
  }
})
