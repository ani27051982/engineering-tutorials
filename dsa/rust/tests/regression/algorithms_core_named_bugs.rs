//! Named regressions for the CORE categories (sorting, searching, graph
//! traversal, shortest paths, minimum spanning tree, graph ordering): one
//! test per bug that is easy to reintroduce. Each name states the bug it
//! guards against, and the comment says how the buggy version fails.
//!
//! Author: Animesh Kumar Dubey

use crate::support::with_small_stack;
use dsa::algorithms::graphordering::kosaraju::kosaraju;
use dsa::algorithms::graphordering::tarjan::tarjan;
use dsa::algorithms::graphordering::topologicalsortdfs::topological_sort_dfs;
use dsa::algorithms::graphordering::topologicalsortkahn::topological_sort_kahn;
use dsa::algorithms::graphtraversal::bipartitecheck::bipartite_coloring;
use dsa::algorithms::graphtraversal::cycledetection::has_cycle;
use dsa::algorithms::minimumspanningtree::kruskal::kruskal;
use dsa::algorithms::minimumspanningtree::prim::prim;
use dsa::algorithms::searching::binarysearchonanswer::{min_eating_speed, ship_within_days};
use dsa::algorithms::searching::exponentialsearch::exponential_search;
use dsa::algorithms::searching::interpolationsearch::interpolation_search;
use dsa::algorithms::searching::jumpsearch::jump_search;
use dsa::algorithms::shortestpath::astar::astar_grid;
use dsa::algorithms::shortestpath::bellmanford::bellman_ford;
use dsa::algorithms::shortestpath::dijkstra::dijkstra;
use dsa::algorithms::shortestpath::error::ShortestPathError;
use dsa::algorithms::shortestpath::floydwarshall::floyd_warshall;
use dsa::algorithms::sorting::bucketsort::bucket_sort;
use dsa::algorithms::sorting::countingsort::counting_sort_by_key;
use dsa::algorithms::sorting::mergesort::merge_sort_by_key;
use dsa::algorithms::sorting::radixsort::{radix_sort, radix_sort_by_key};
use dsa::algorithms::sorting::timsort::{tim_sort, tim_sort_by_key};

// ---- sorting -------------------------------------------------------------

#[test]
fn bucket_sort_maximum_lands_in_bucket_n_minus_one() {
    // Bug: dividing by (max - min) instead of (max - min + 1) sends the
    // maximum to bucket n, one past the end (a panic in Rust).
    assert_eq!(bucket_sort(&[10, 0, 10, 5]), vec![0, 5, 10, 10]);
}

#[test]
fn radix_sort_handles_negative_numbers() {
    // Bug: taking digits of negative keys (-45 % 10 == -5 in Rust) or
    // forgetting the shift by the minimum misorders negatives.
    assert_eq!(
        radix_sort(&[-45, 170, -2, 0, -802]),
        vec![-802, -45, -2, 0, 170]
    );
    let records = [(-5, 'g'), (10, 'f'), (-5, 'e'), (-100, 'b')];
    assert_eq!(
        radix_sort_by_key(&records, |r| r.0),
        vec![(-100, 'b'), (-5, 'g'), (-5, 'e'), (10, 'f')]
    );
}

#[test]
fn tim_sort_does_not_reverse_non_strict_descending_runs() {
    // Bug: reversing a run like 5a 5b 4c 4d flips the equal keys.
    let records = [
        (5, 'a'),
        (5, 'b'),
        (4, 'c'),
        (4, 'd'),
        (3, 'e'),
        (3, 'f'),
        (2, 'g'),
    ];
    assert_eq!(
        tim_sort_by_key(&records, |r| r.0),
        vec![
            (2, 'g'),
            (3, 'e'),
            (3, 'f'),
            (4, 'c'),
            (4, 'd'),
            (5, 'a'),
            (5, 'b')
        ]
    );
}

#[test]
fn counting_sort_places_right_to_left_to_stay_stable() {
    // Bug: walking the input left to right with END positions reverses
    // every group of equal keys.
    let records = [(1, 'd'), (1, 'c'), (1, 'b'), (1, 'a')];
    assert_eq!(
        counting_sort_by_key(&records, |r| r.0),
        Ok(records.to_vec())
    );
}

#[test]
fn merge_sort_takes_left_element_on_ties() {
    // Bug: `<` instead of `<=` in the merge takes the right element first.
    let records = [(1, 'd'), (1, 'c'), (0, 'b'), (1, 'a')];
    assert_eq!(
        merge_sort_by_key(&records, |r| r.0),
        vec![(0, 'b'), (1, 'd'), (1, 'c'), (1, 'a')]
    );
}

#[test]
fn tim_sort_on_100000_elements_merges_without_deep_recursion() {
    // Timsort merges iteratively from a run stack; this also exercises
    // many merges (100000 / 32 runs) on a small stack.
    with_small_stack(|| {
        let input: Vec<i64> = (0..100_000).map(|i| (i * 7919) % 100_003).collect();
        let mut expected = input.clone();
        expected.sort();
        assert_eq!(tim_sort(&input), expected);
    });
}

// ---- searching -----------------------------------------------------------

#[test]
fn interpolation_search_all_equal_does_not_divide_by_zero() {
    // Bug: items[hi] - items[lo] == 0 as a divisor panics.
    assert_eq!(interpolation_search(&[7, 7, 7, 7, 7], 7), Some(0));
    assert_eq!(interpolation_search(&[7, 7, 7, 7, 7], 8), None);
}

#[test]
fn jump_search_returns_leftmost_duplicate() {
    // Bug: comparing a block's FIRST element skips into the middle of a
    // run of duplicates that straddles a block boundary.
    let items = [0, 1, 2, 3, 3, 3, 3, 3, 3, 4, 5, 6, 7, 8, 9, 10];
    assert_eq!(jump_search(&items, &3), Some(3));
}

#[test]
fn exponential_search_covers_index_zero_and_the_last_index() {
    // Bug: starting the window at `bound` (not `bound / 2`) skips index 0;
    // not clamping to n - 1 skips the last element.
    let items: Vec<i32> = (0..17).collect();
    assert_eq!(exponential_search(&items, &0), Some(0));
    assert_eq!(exponential_search(&items, &16), Some(16));
}

#[test]
fn ship_capacity_lower_bound_is_the_heaviest_package() {
    // Bug: searching from capacity 1 returns a capacity that cannot lift
    // the single package (the greedy count never fails, it just adds days).
    assert_eq!(ship_within_days(&[10], 1), Ok(10));
    assert_eq!(ship_within_days(&[5, 5, 5], 3), Ok(5));
}

#[test]
fn koko_uses_an_integer_ceiling_on_huge_piles() {
    // Bug: (p as f64 / k as f64).ceil() loses precision for huge piles.
    assert_eq!(min_eating_speed(&[1_000_000_000], 2), Ok(500_000_000));
    assert_eq!(min_eating_speed(&[(1 << 53) + 1], 1), Ok((1 << 53) + 1));
}

// ---- graph traversal -----------------------------------------------------

#[test]
fn undirected_cycle_check_skips_only_the_arrival_edge() {
    // Bug A: skipping every edge back to the parent misses parallel edges.
    // Bug B: skipping no edge reports a single edge as a cycle.
    assert_eq!(has_cycle(2, &[(0, 1), (0, 1)], false), Ok(true));
    assert_eq!(has_cycle(2, &[(0, 1)], false), Ok(false));
}

#[test]
fn directed_cycle_check_uses_on_stack_colour_not_visited() {
    // Bug: a visited flag reports the edge 2 -> 1 (1 already finished).
    assert_eq!(
        has_cycle(4, &[(0, 1), (2, 1), (2, 3), (3, 0)], true),
        Ok(false)
    );
}

#[test]
fn bipartite_check_visits_every_component() {
    // Bug: colouring only from vertex 0 misses the triangle 2-3-4.
    let edges = [(0, 1), (2, 3), (3, 4), (4, 2), (5, 2)];
    assert_eq!(bipartite_coloring(6, &edges), Ok(None));
}

// ---- shortest paths ------------------------------------------------------

#[test]
fn dijkstra_distances_above_32_bits() {
    // Bug: u32/i32 sums overflow past 4 294 967 295 / 2 147 483 647.
    let edges = [
        (0, 1, 1_000_000_000),
        (1, 2, 1_000_000_000),
        (2, 3, 2_500_000_000),
    ];
    assert_eq!(
        dijkstra(4, &edges, true, 0).unwrap()[3],
        Some(4_500_000_000)
    );
}

#[test]
fn bellman_ford_never_relaxes_from_an_unreachable_vertex() {
    // Bug: "infinity + (-1)" looks smaller than infinity, so the
    // unreachable negative cycle 2 <-> 3 is reported as an error.
    let edges = [(0, 1, 1), (2, 3, -1), (3, 2, -1)];
    assert_eq!(
        bellman_ford(4, &edges, true, 0),
        Ok(vec![Some(0), Some(1), None, None])
    );
}

#[test]
fn bellman_ford_reports_undirected_negative_edge() {
    // Bug: adding an undirected edge in one direction only hides the
    // negative 2-cycle 1 -> 2 -> 1.
    assert_eq!(
        bellman_ford(3, &[(0, 1, 2), (1, 2, -1)], false, 0),
        Err(ShortestPathError::NegativeCycle)
    );
}

#[test]
fn floyd_warshall_k_loop_is_outermost() {
    // Bug: with k innermost, d[0][3] is fixed before d[1][3] is known.
    let edges = [(0, 1, 5), (0, 3, 10), (1, 2, 3), (2, 3, 1)];
    assert_eq!(floyd_warshall(4, &edges, true).unwrap()[0][3], Some(9));
}

#[test]
fn astar_heuristic_into_a_dead_end_still_finds_the_optimum() {
    // Bug: closing cells when they are pushed (not popped), or an
    // overestimating heuristic, returns a longer path here.
    let grid = [".......", "..###..", "....#..", "..###..", "......."];
    assert_eq!(astar_grid(&grid, (2, 3), (2, 5)), Ok(Some(10)));
}

// ---- minimum spanning tree -----------------------------------------------

#[test]
fn kruskal_sort_is_stable_on_ties() {
    // Bug: an unstable sort may accept (0, 2, 2) instead of (1, 2, 2).
    let edges = [(2, 3, 1), (0, 1, 1), (1, 2, 2), (0, 2, 2), (0, 3, 5)];
    assert_eq!(
        kruskal(4, &edges),
        Ok(vec![(2, 3, 1), (0, 1, 1), (1, 2, 2)])
    );
}

#[test]
fn prim_spans_every_component() {
    // Bug: stopping when the heap first empties leaves 3-4 out.
    assert_eq!(
        prim(5, &[(0, 1, 3), (3, 4, 1)]),
        Ok(vec![(0, 1, 3), (3, 4, 1)])
    );
}

#[test]
fn mst_never_accepts_a_negative_self_loop() {
    // Bug: a self-loop of weight -5 is the cheapest edge but joins nothing.
    let edges = [(0, 0, -5), (0, 1, 2), (1, 2, 2)];
    assert_eq!(kruskal(3, &edges), Ok(vec![(0, 1, 2), (1, 2, 2)]));
    assert_eq!(prim(3, &edges), Ok(vec![(0, 1, 2), (1, 2, 2)]));
}

// ---- graph ordering ------------------------------------------------------

#[test]
fn kahn_uses_a_fifo_queue_not_a_stack() {
    // Bug: a stack pops 3 before 1 and gives [3, 0, 1, 4, 2].
    let edges = [(3, 4), (1, 4), (3, 0), (1, 2), (0, 2)];
    assert_eq!(topological_sort_kahn(5, &edges), Ok(vec![1, 3, 4, 0, 2]));
}

#[test]
fn topological_dfs_reverses_post_order_and_detects_unreachable_cycles() {
    assert_eq!(
        topological_sort_dfs(4, &[(0, 1), (1, 2), (2, 3)]),
        Ok(vec![0, 1, 2, 3])
    );
    assert_eq!(
        topological_sort_dfs(4, &[(0, 1), (2, 3), (3, 2)]),
        Ok(vec![])
    );
}

#[test]
fn tarjan_low_link_ignores_vertices_off_the_stack() {
    // Bug: using index[v] for a v in a finished SCC glues {3, 4} to {0, 1, 2}.
    let edges = [(3, 4), (4, 3), (0, 1), (1, 2), (2, 0), (2, 3), (5, 5)];
    let expected = vec![vec![0, 1, 2], vec![3, 4], vec![5]];
    assert_eq!(tarjan(6, &edges), Ok(expected.clone()));
    assert_eq!(kosaraju(6, &edges), Ok(expected));
}

#[test]
fn scc_and_topological_sort_survive_a_200000_vertex_path_on_a_small_stack() {
    // Bug: recursive DFS overflows the stack on long paths; these lessons
    // keep an explicit stack of frames.
    with_small_stack(|| {
        let n = 200_000;
        let path: Vec<(usize, usize)> = (0..n - 1).map(|i| (i, i + 1)).collect();
        assert_eq!(tarjan(n, &path).unwrap().len(), n);
        assert_eq!(kosaraju(n, &path).unwrap().len(), n);
        assert_eq!(topological_sort_dfs(n, &path).unwrap().len(), n);
        assert_eq!(has_cycle(n, &path, true), Ok(false));
    });
}
