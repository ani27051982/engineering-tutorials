# algorithms/greedy/jobsequencing/job_sequencing.R
#
# Job sequencing with deadlines: unit-time jobs, each with a deadline and a
# profit; schedule a subset for maximum total profit.
#
# Author: Animesh Kumar Dubey

#' Read jobs into three vectors (private helper).
#'
#' @param jobs List of `list(id, deadline, profit)` triples.
#' @return `list(id = <character>, deadline = <numeric>, profit = <numeric>)`.
#' @keywords internal
more_job_columns <- function(jobs) {
  if (!is.list(jobs)) raise_value_error("jobs must be a list of list(id, deadline, profit)")
  ok <- vapply(jobs, function(j) length(j) == 3L && length(j[[1]]) == 1L &&
                 is.numeric(j[[2]]) && length(j[[2]]) == 1L && !is.na(j[[2]]) &&
                 is.numeric(j[[3]]) && length(j[[3]]) == 1L && !is.na(j[[3]]), logical(1))
  if (!all(ok)) raise_value_error("every job must be list(id, deadline, profit)")
  list(id = vapply(jobs, function(j) as.character(j[[1]]), character(1)),
       deadline = vapply(jobs, function(j) as.numeric(j[[2]]), numeric(1)),
       profit = vapply(jobs, function(j) as.numeric(j[[3]]), numeric(1)))
}

#' Schedule unit-time jobs with deadlines for maximum profit (greedy).
#'
#' Slot `t` (`t = 1..max deadline`) is the time unit `(t-1, t]`; a job with
#' deadline `d` may use any slot `t <= d`. Steps:
#' 1. Order jobs by profit, highest first; equal profits keep input order.
#' 2. Put each job in the LATEST free slot `t <= deadline`, or skip it when
#'    every such slot is taken. Taking the latest slot keeps the early slots
#'    free for jobs with tighter deadlines (taking the earliest loses profit).
#' 3. The schedule is the filled slots in slot order.
#' The profit is the maximum possible (exchange argument on the
#' highest-profit job). O(n log n + n * D) time with this simple slot scan,
#' D = largest deadline; a disjoint-set "next free slot" structure makes the
#' scan almost O(1) per job. O(n + D) space.
#'
#' @param jobs List of `list(id, deadline, profit)`; deadlines >= 1 and
#'   profits >= 0 (zero-profit jobs are scheduled if a slot is free).
#' @return `list(profit = <double>, count = <double>, schedule = <character ids>)`.
#'   `tutorial_value_error` for a deadline < 1 or a negative profit.
#' @examples
#' job_sequencing(list(list("a", 2, 100), list("b", 1, 19), list("c", 2, 27)))
#' # profit 127, count 2, schedule c("c", "a")
job_sequencing <- function(jobs) {
  cols <- more_job_columns(jobs)
  if (any(cols$deadline < 1)) raise_value_error("every deadline must be >= 1")
  if (any(cols$profit < 0)) raise_value_error("every profit must be >= 0")
  n <- length(cols$id)
  if (n == 0L) return(list(profit = 0, count = 0, schedule = character(0)))
  # Slot t lives at slots[t]: slot numbers start at 1, exactly like R.
  # (Do not shrink the table to n slots: a job with a far deadline must still
  # go to the latest slot <= its deadline, or the slot ORDER changes.)
  slots <- rep(NA_integer_, max(floor(cols$deadline)))
  for (job in order(-cols$profit, seq_len(n))) {
    t <- floor(cols$deadline[job])
    while (t >= 1 && !is.na(slots[t])) t <- t - 1
    if (t >= 1) slots[t] <- job
  }
  filled <- slots[!is.na(slots)]
  list(profit = sum(cols$profit[filled]), count = as.numeric(length(filled)), schedule = cols$id[filled])
}
