# algorithms/dynamicprogramming/coinchange/coin_change.R
#
# Coin change (fewest coins), bottom-up dynamic programming.
#
# R note on numbers: R integers are 32-bit (max about 2.1e9), so results are
# doubles. Doubles represent every whole number up to 2^53 exactly.
#
# Author: Animesh Kumar Dubey

#' Fewest coins that add up to `amount` (unlimited coins of each value).
#'
#' dp[x] = fewest coins for amount x = 1 + min over coins c <= x of dp[x - c].
#' Greedy (always the largest coin) fails for coins like 1, 3, 4 and amount
#' 6 (greedy 4+1+1, optimum 3+3), which is why DP is needed.
#' O(amount * length(coins)) time, O(amount) space.
#'
#' @param coins Vector of positive whole coin values.
#' @param amount Non-negative whole target.
#' @return Minimum number of coins, or -1 if the amount cannot be made.
#' @examples
#' coin_change(c(1, 2, 5), 11)  # 3
coin_change <- function(coins, amount) {
  coins <- unlist(coins)
  amount <- as_whole_count(amount, "amount")
  if (length(coins) > 0 && (!is.numeric(coins) || any(coins <= 0) || any(coins != floor(coins)))) {
    raise_value_error("coins must be positive whole numbers")
  }
  unreachable <- amount + 1  # more coins than any real answer can need
  dp <- c(0, rep(unreachable, amount))  # dp[x + 1] answers amount x
  for (x in seq_len(amount)) {
    for (c in coins) {
      if (c <= x) dp[x + 1] <- min(dp[x + 1], dp[x - c + 1] + 1)
    }
  }
  if (dp[amount + 1] > amount) -1 else dp[amount + 1]
}

# ---- Demo -------------------------------------------------------------------

#' Demo: the fewest coins for an amount, or -1 when it cannot be made.
#'
#' Run it from dsa/r (any other working directory works too: load_all.R is
#' found from this file's own path):
#'
#'     Rscript algorithms/dynamicprogramming/coinchange/coin_change.R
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

    cat("== Coin change ==\n")
    show("coin_change(c(1, 2, 5), 11)", coin_change(c(1, 2, 5), 11))
    # Greedy would take 4 + 1 + 1; the DP finds 3 + 3.
    show("coin_change(c(1, 3, 4), 6)", coin_change(c(1, 3, 4), 6))
    show("coin_change(c(2), 3)", coin_change(c(2), 3))      # impossible
    show("coin_change(c(1, 2), 0)", coin_change(c(1, 2), 0))  # edge case: zero coins
    show("coin_change(c(0, 1), 3)", coin_change(c(0, 1), 3))  # error path
  })
}
