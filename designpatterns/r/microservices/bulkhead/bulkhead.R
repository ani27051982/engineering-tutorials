# Bulkhead pattern: isolate each downstream dependency in its own pool of
# concurrent-call slots, the way a ship's bulkheads split the hull so one leak
# cannot sink the whole ship.
#
#   acquire(id)  slot free                      -> "active"   (runs now)
#                all slots busy, queue has room -> "queued"   (FIFO, waits)
#                all slots busy, queue full     -> "rejected" (fail fast, counted)
#   release(id)  queue not empty -> the OLDEST queued call takes the slot
#
# Every Bulkhead has its own slots, so a slow "payments" dependency that holds
# all of its slots cannot take any of "catalog"'s; BulkheadRegistry keeps one
# bulkhead per downstream name.
#
# acquire/release model calls that span time (start now, finish later), which
# is how the queue becomes visible in a deterministic, single-threaded lesson.
# execute(fn) wraps one ordinary synchronous call: a caller that cannot wait
# is rejected (condition class `bulkhead_full_error`) instead of queued.
# Behaviour matches fixtures/regression/bulkhead.json.
#
# Author: Animesh Kumar Dubey

#' Signal that a bulkhead had no free slot for execute().
#' @param name The bulkhead's name.
bulkhead_full_error <- function(name) {
  stop(errorCondition(sprintf("bulkhead '%s' is full", name),
                      class = "bulkhead_full_error", bulkhead = name, status = 503L))
}

#' One isolated pool: `max_concurrent` slots plus a FIFO queue of at most
#' `max_queue` waiting calls.
#'
#' Invariant: the queue is only non-empty while every slot is taken, so a new
#' call can never overtake one that is already waiting.
#'
#' @examples
#' b <- Bulkhead$new("payments", max_concurrent = 1, max_queue = 1)
#' b$acquire("a")   # "active"
#' b$acquire("b")   # "queued"
#' b$release("a")   # "b"
Bulkhead <- R6::R6Class(
  "Bulkhead",
  public = list(
    #' @field name The dependency this bulkhead protects.
    name = NULL,
    #' @field max_concurrent Number of slots.
    max_concurrent = NULL,
    #' @field max_queue Most calls allowed to wait.
    max_queue = NULL,

    #' @description Create an empty bulkhead.
    #' @param name Dependency name.
    #' @param max_concurrent Slots (>= 1).
    #' @param max_queue Queue size (>= 0).
    initialize = function(name, max_concurrent, max_queue) {
      if (max_concurrent < 1 || max_queue < 0) {
        stop("max_concurrent must be >= 1 and max_queue >= 0")
      }
      self$name <- name
      self$max_concurrent <- max_concurrent
      self$max_queue <- max_queue
    },

    #' @description Admit, queue or reject the call `id`. Rejection is a
    #'   normal answer, not an error.
    #' @param id Call id (string).
    #' @return "active", "queued" or "rejected".
    acquire = function(id) {
      if (id %in% private$active || id %in% private$queue) {
        stop(sprintf("call '%s' is already in bulkhead '%s'", id, self$name))
      }
      if (length(private$active) < self$max_concurrent) {
        private$active <- c(private$active, id)
        return("active")
      }
      if (length(private$queue) < self$max_queue) {
        private$queue <- c(private$queue, id)
        return("queued")
      }
      private$rejected <- private$rejected + 1L
      "rejected"
    },

    #' @description Free the slot of the active call `id`.
    #' @param id Call id; must be active (not unknown, not only queued).
    #' @return The id of the oldest queued call, which now holds the slot, or
    #'   NULL when nobody was waiting.
    release = function(id) {
      if (!id %in% private$active) {
        stop(sprintf("call '%s' is not active in bulkhead '%s'", id, self$name))
      }
      private$active <- private$active[private$active != id]
      if (length(private$queue) == 0) return(NULL)
      # Hand the slot over directly instead of letting callers race for it:
      # FIFO is what makes the queue fair.
      promoted <- private$queue[[1]]
      private$queue <- private$queue[-1]
      private$active <- c(private$active, promoted)
      promoted
    },

    #' @description Run `fn` in a free slot and always release the slot
    #'   afterwards, also when `fn` fails.
    #' @param fn Zero-argument function.
    #' @return Whatever `fn` returns. Errors with class `bulkhead_full_error`
    #'   (counted as a rejection, `fn` not run) when no slot is free: a
    #'   synchronous caller cannot wait in the queue.
    execute = function(fn) {
      # A free slot implies an empty queue (the invariant), so taking it here
      # never overtakes a waiting call.
      if (length(private$active) >= self$max_concurrent) {
        private$rejected <- private$rejected + 1L
        bulkhead_full_error(self$name)
      }
      # R strings cannot hold NUL (the other languages' trick), so skip any
      # internal id a caller happens to be using: the ids must never clash,
      # or releasing one call would free the other's slot.
      repeat {
        private$next_id <- private$next_id + 1L
        id <- sprintf("<execute-%d>", private$next_id)
        if (!id %in% private$active && !id %in% private$queue) break
      }
      private$active <- c(private$active, id)
      on.exit(self$release(id), add = TRUE)
      fn()
    },

    #' @description Calls holding a slot right now.
    #' @return Integer.
    active_count = function() length(private$active),

    #' @description Calls waiting for a slot.
    #' @return Integer.
    queued_count = function() length(private$queue),

    #' @description Calls turned away since the bulkhead was created.
    #' @return Integer.
    rejected_count = function() private$rejected,

    #' @description TRUE when every slot is taken (a health check reports this).
    #' @return Logical.
    is_saturated = function() length(private$active) == self$max_concurrent
  ),
  private = list(
    active = character(0),
    queue = character(0),
    rejected = 0L,
    next_id = 0L
  )
)

#' One Bulkhead per downstream dependency, looked up by name.
#'
#' @examples
#' registry <- BulkheadRegistry$new()
#' registry$register("payments", 1, 0)
#' registry$get("payments")$acquire("p1")
BulkheadRegistry <- R6::R6Class(
  "BulkheadRegistry",
  public = list(
    #' @description Create and return the bulkhead for `name`.
    #' @param name Dependency name (must be new).
    #' @param max_concurrent Slots (>= 1).
    #' @param max_queue Queue size (>= 0).
    #' @return The new Bulkhead.
    register = function(name, max_concurrent, max_queue) {
      if (!is.null(private$bulkheads[[name]])) {
        stop(sprintf("bulkhead '%s' already registered", name))
      }
      bulkhead <- Bulkhead$new(name, max_concurrent, max_queue)
      private$bulkheads[[name]] <- bulkhead
      bulkhead
    },

    #' @description The bulkhead for `name`; errors if it was never registered.
    #' @param name Dependency name.
    #' @return A Bulkhead.
    get = function(name) {
      bulkhead <- private$bulkheads[[name]]
      if (is.null(bulkhead)) stop(sprintf("no bulkhead named '%s'", name))
      bulkhead
    },

    #' @description All registered names, sorted by bytes (not the locale's collation).
    #' @return Character vector.
    names = function() sort(as.character(names(private$bulkheads)), method = "radix")
  ),
  private = list(
    bulkheads = list()
  )
)

# ---- Demo: run this file as a script ---------------------------------------

#' Demo of the Bulkhead lesson: runs only when this file is executed.
#'
#' Gives each dependency its own Bulkhead (slots plus a FIFO queue) from a
#' registry, fills one up, promotes queued calls on release and rejects overflow.
#'
#' Run it from designpatterns/r (any working directory works):
#'   Rscript microservices/bulkhead/bulkhead.R
#'
#' load_all.R, run_tests.R, source() and sys.source() all evaluate this file
#' inside a function call, so sys.nframe() is above 0 there and the block is
#' skipped; only `Rscript <file>` runs it at the top level (frame 0). The demo
#' lives in local(), so it adds no top-level names.
if (sys.nframe() == 0L) local({
  # Walk up from this script's own path to the folder holding load_all.R,
  # then load every lesson into this local scope (some lessons reuse helpers
  # from others, e.g. http_response() from apigateway.R).
  script <- grep("^--file=", commandArgs(trailingOnly = FALSE), value = TRUE)
  dir <- if (length(script)) dirname(normalizePath(sub("^--file=", "", script[[1]]))) else getwd()
  while (!file.exists(file.path(dir, "load_all.R"))) {
    if (dirname(dir) == dir) stop("load_all.R not found above this script")
    dir <- dirname(dir)
  }
  source(file.path(dir, "load_all.R"), local = environment())
  # Print one "step -> result" line; catch an error and print it instead.
  show <- function(step, value) {
    text <- vapply(as.list(value), function(v) paste(format(v, scientific = FALSE, trim = TRUE), collapse = " "), "")
    cat(step, " -> ", if (length(text)) paste(text, collapse = ", ") else "(none)", "\n", sep = "")
  }
  attempt <- function(expr) tryCatch(expr, error = function(e) paste("error:", conditionMessage(e)))

  cat("== Bulkhead ==\n")
  registry <- BulkheadRegistry$new()
  payments <- registry$register("payments", max_concurrent = 2, max_queue = 1)
  registry$register("search", max_concurrent = 5, max_queue = 0)
  show("registry$names()", registry$names())
  show("acquire c1, c2, c3, c4", vapply(c("c1", "c2", "c3", "c4"), payments$acquire, ""))
  show("active / queued / rejected", c(payments$active_count(), payments$queued_count(), payments$rejected_count()))
  # Releasing a slot hands it to the oldest queued call.
  show("release('c1') promotes", payments$release("c1"))
  show("is_saturated()", payments$is_saturated())
  # The search pool is untouched: one slow dependency cannot starve the others.
  show("search$execute(...) while payments is full", registry$get("search")$execute(function() "3 results"))
  show("payments$execute(...) while full", attempt(payments$execute(function() "charged")))
  payments$release("c2"); payments$release("c3")
  show("after releasing c2, c3: execute(...)", payments$execute(function() "charged"))
  show("active after execute() returns (slot freed)", payments$active_count())
  show("release('c9')", attempt(payments$release("c9")))
  show("registry$get('email')", attempt(registry$get("email")))
})
