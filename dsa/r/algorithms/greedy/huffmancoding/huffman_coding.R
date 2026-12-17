# algorithms/greedy/huffmancoding/huffman_coding.R
#
# Huffman coding: build an optimal prefix code by repeatedly merging the two
# least frequent nodes.
#
# Why a tie-break rule? With equal frequencies several trees are optimal, and
# which one a program builds depends on how its heap orders equal keys, which
# differs between libraries and languages. To make the codes identical in
# all six languages, every node gets a CREATION NUMBER (leaves 0..n-1 in input
# order, internal nodes n, n+1, ... as they are created) and the heap is
# ordered by (frequency, creation number), a total order.
#
# Author: Animesh Kumar Dubey

#' Read Huffman input into symbols and frequencies (private helper).
#'
#' Accepts a list of `list(symbol, frequency)` pairs (the fixture shape) or a
#' named numeric vector such as `c(a = 45, b = 13)`.
#'
#' @param freqs Candidate input.
#' @return `list(symbols = <character>, freq = <numeric>)`.
#' @keywords internal
more_huffman_input <- function(freqs) {
  if (is.numeric(freqs) && !is.null(names(freqs))) {
    return(list(symbols = names(freqs), freq = unname(as.numeric(freqs))))
  }
  if (!is.list(freqs)) raise_value_error("freqs must be a list of list(symbol, frequency) pairs")
  ok <- vapply(freqs, function(p) length(p) == 2L && length(p[[1]]) == 1L &&
                 is.numeric(p[[2]]) && length(p[[2]]) == 1L && !is.na(p[[2]]), logical(1))
  if (!all(ok)) raise_value_error("every entry must be a pair list(symbol, frequency)")
  list(symbols = vapply(freqs, function(p) as.character(p[[1]]), character(1)),
       freq = vapply(freqs, function(p) as.numeric(p[[2]]), numeric(1)))
}

#' Huffman codes with the canonical (frequency, creation number) tie-break.
#'
#' Steps:
#' 1. Every symbol is a leaf; leaf `i` (0-based input position) has creation
#'    number `i`. Put all leaves in a min-heap keyed by
#'    `(frequency, creation number)`.
#' 2. While more than one node is left: pop `x`, then pop `y`; create a node
#'    with frequency `freq(x) + freq(y)`, LEFT child `x` (bit "0"), RIGHT
#'    child `y` (bit "1"), and the next creation number; push it.
#' 3. A symbol's code is the path from the root to its leaf.
#'    A single symbol gets the code "0" (an empty code could not be written).
#' Greedy argument: the two rarest symbols can always be siblings at the
#' deepest level of some optimal tree, so merging them first is safe.
#' O(n log n) time (n pushes and pops on a binary heap), O(n) space.
#'
#' @param freqs List of `list(symbol, frequency)` pairs, or a named numeric
#'   vector. Frequencies must be > 0 and symbols distinct.
#' @return Named character vector: names are the symbols in INPUT order,
#'   values their codes of "0"/"1". `tutorial_value_error` for an empty
#'   input, a frequency `<= 0` or a duplicate symbol.
#' @examples
#' huffman_codes(list(list("a", 45), list("b", 13), list("c", 12)))
#' # a = "1", b = "01", c = "00"
huffman_codes <- function(freqs) {
  input <- more_huffman_input(freqs)
  symbols <- input$symbols
  n <- length(symbols)
  if (n == 0L) raise_value_error("huffman_codes needs at least one symbol")
  if (any(input$freq <= 0)) raise_value_error("every frequency must be > 0")
  if (anyDuplicated(symbols) > 0L) raise_value_error("symbols must be distinct")
  if (n == 1L) return(stats::setNames("0", symbols))

  # Node k (1-based in R) has creation number k - 1. Internal nodes are
  # appended, so a node's R position also encodes its creation order.
  total <- 2L * n - 1L
  node_freq <- c(input$freq, numeric(n - 1L))
  left <- integer(total)
  right <- integer(total)

  # A binary min-heap of node positions, ordered by (frequency, position).
  heap <- integer(0)
  size <- 0L
  less <- function(a, b) node_freq[a] < node_freq[b] || (node_freq[a] == node_freq[b] && a < b)
  push <- function(node) {
    size <<- size + 1L
    i <- size
    heap[i] <<- node
    while (i > 1L && less(heap[i], heap[i %/% 2L])) {        # sift up
      heap[c(i, i %/% 2L)] <<- heap[c(i %/% 2L, i)]
      i <- i %/% 2L
    }
  }
  pop <- function() {
    top <- heap[1L]
    heap[1L] <<- heap[size]
    size <<- size - 1L
    i <- 1L
    repeat {                                                # sift down
      smallest <- i
      for (child in c(2L * i, 2L * i + 1L)) {
        if (child <= size && less(heap[child], heap[smallest])) smallest <- child
      }
      if (smallest == i) break
      heap[c(i, smallest)] <<- heap[c(smallest, i)]
      i <- smallest
    }
    top
  }

  for (leaf in seq_len(n)) push(leaf)
  for (created in (n + 1L):total) {
    x <- pop()
    y <- pop()
    node_freq[created] <- node_freq[x] + node_freq[y]
    left[created] <- x                                      # first popped: bit "0"
    right[created] <- y                                     # second popped: bit "1"
    push(created)
  }

  # Walk from the root (the last node created) with an explicit stack, so a
  # very skewed tree cannot hit R's recursion limit.
  codes <- character(n)
  stack_nodes <- total
  stack_prefix <- ""
  while (length(stack_nodes) > 0L) {
    last <- length(stack_nodes)
    node <- stack_nodes[last]
    prefix <- stack_prefix[last]
    stack_nodes <- stack_nodes[-last]
    stack_prefix <- stack_prefix[-last]
    if (node <= n) {
      codes[node] <- prefix
    } else {
      stack_nodes <- c(stack_nodes, right[node], left[node])
      stack_prefix <- c(stack_prefix, paste0(prefix, "1"), paste0(prefix, "0"))
    }
  }
  stats::setNames(codes, symbols)
}

#' Total length of the Huffman-encoded message, in bits.
#'
#' Sum over symbols of `frequency * length(code)`, which Huffman coding
#' minimises among all prefix codes. O(n log n) (it builds the codes).
#'
#' @param freqs Same input as [huffman_codes()].
#' @return The number of bits, a double. Same errors as [huffman_codes()].
#' @examples
#' huffman_total_bits(list(list("a", 1), list("b", 1), list("c", 2)))  # 6
huffman_total_bits <- function(freqs) {
  codes <- huffman_codes(freqs)
  freq <- more_huffman_input(freqs)$freq
  sum(freq * nchar(codes))
}

# ---- Demo -------------------------------------------------------------------

#' Demo: prefix-free codes from symbol frequencies.
#'
#' Run it from dsa/r (any other working directory works too: load_all.R is
#' found from this file's own path):
#'
#'     Rscript algorithms/greedy/huffmancoding/huffman_coding.R
#'
#' The block runs only when Rscript executes this file as a script, where
#' `sys.nframe()` is 0. load_all.R, run_tests.R and
#' dsa_r_check_unique_names() source the file from inside a function
#' (`sys.nframe() > 0`), so for them it does nothing; the demo's helpers live
#' inside local() so it adds no top-level names either.
if (sys.nframe() == 0L) {
  # Load every lesson the way the tests do. source() runs at top level so
  # that load_all.R can find its own folder from the path it was given.
  source(local({
    script <- grep("^--file=", commandArgs(trailingOnly = FALSE), value = TRUE)[[1L]]
    dir <- dirname(normalizePath(sub("^--file=", "", script)))
    while (!file.exists(file.path(dir, "load_all.R"))) {
      if (identical(dirname(dir), dir)) stop("cannot find load_all.R above ", script)
      dir <- dirname(dir)
    }
    file.path(dir, "load_all.R")
  }))
  local({
    # fmt(): one value as text; vectors and lists in [..], strings quoted.
    fmt <- function(x) {
      if (is.null(x)) return("NULL")
      if (is.environment(x)) return(paste0("<", class(x)[[1L]], ">"))
      if (is.list(x)) return(paste0("[", paste(vapply(x, fmt, ""), collapse = ", "), "]"))
      text <- if (is.character(x)) sprintf("\"%s\"", x) else
        vapply(x, function(v) format(v, scientific = FALSE, digits = 10), "")
      if (length(x) == 1L) text else paste0("[", paste(text, collapse = ", "), "]")
    }
    # show(): print "label -> value"; a tutorial error is caught and printed,
    # so the demo can show an error path and keep going.
    show <- function(label, expr) {
      value <- tryCatch(fmt(expr), tutorial_error = function(e) paste("error:", conditionMessage(e)))
      cat(label, " -> ", value, "\n", sep = "")
    }
    say <- function(...) cat(sprintf(...), "\n", sep = "")

    cat("== Huffman coding ==\n")
    freqs <- c(a = 45, b = 13, c = 12, d = 16, e = 9, f = 5)
    codes <- huffman_codes(freqs)
    say("huffman_codes(a 45, b 13, c 12, d 16, e 9, f 5) -> %s", paste(names(codes), codes, sep = "=", collapse = " "))
    # Frequent symbols get short codes: total bits instead of 3 bits x 100 symbols.
    show("huffman_total_bits(same)", huffman_total_bits(freqs))
    one <- huffman_codes(c(z = 7))
    say("huffman_codes(z 7) -> %s", paste(names(one), one, sep = "=", collapse = " "))  # edge case: one symbol
    show("huffman_codes(a 0)", huffman_codes(c(a = 0)))  # error path
  })
}
