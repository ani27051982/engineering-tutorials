# load_all.R
#
# Sources every .R file of the R DSA tutorial into the global environment.
# This folder is a set of lessons, not an installable package, so this file
# plays the role of library().
#
# Usage, from any working directory:
#   source("path/to/dsa/r/load_all.R")
#   arr <- DynamicArray$new()
#
# Requires the R6 package (install.packages("R6")).
#
# LOAD ORDER (discovered, never listed by hand, so a new lesson file is
# picked up without editing this file):
#   1. common/*.R                         shared helpers (errors, inputs, equality)
#   2. datastructures/**/*.R              recursively, sorted by path
#   3. algorithms/graphutil/*.R           support code for the graph algorithms
#   4. algorithms/**/*.R                  recursively, sorted by path (graphutil excluded)
# "Sorted" means byte order of the path relative to its root folder (C
# locale, `sort(method = "radix")`), so the order is the same on every
# machine whatever its language settings.
#
# THE RULE that makes this work: a file may not run top-level code that
# needs a definition from another file while it is being sourced. Defining
# functions and R6 classes is fine, because a function body only looks up
# Queue, Stack, as_numeric_vector, ... when it is CALLED, after everything
# is loaded. The one exception is R6 inheritance (`inherit = Parent`), which
# R6 resolves when the child class is created: the parent class must live in
# the SAME folder and its file name must sort before the child's (for
# example `linked_list.R` before `linked_list_doubly.R`).
#
# Because every file shares the global environment, every top-level name must
# be unique across the whole folder; a later file silently replaces an earlier
# definition with the same name. `dsa_r_check_unique_names()` (used by a unit
# test) catches that.
#
# Author: Animesh Kumar Dubey

#' The .R files of this folder in load order.
#'
#' @param root The dsa/r folder.
#' @return Character vector of paths relative to `root`.
dsa_r_source_files <- function(root) {
  # All .R files below `relative_dir`, as paths relative to `root`, sorted.
  discover <- function(relative_dir, recursive) {
    dir <- file.path(root, relative_dir)
    if (!dir.exists(dir)) return(character(0))
    found <- list.files(dir, pattern = "\\.R$", recursive = recursive)
    file.path(relative_dir, sort(found, method = "radix"))
  }
  algorithms <- discover("algorithms", recursive = TRUE)
  is_graphutil <- startsWith(algorithms, file.path("algorithms", "graphutil", ""))
  c(
    discover("common", recursive = FALSE),
    discover("datastructures", recursive = TRUE),
    discover(file.path("algorithms", "graphutil"), recursive = TRUE),
    algorithms[!is_graphutil]
  )
}

#' Top-level names defined by more than one source file.
#'
#' Sources each file into its own scratch environment and compares the
#' names, so a clash between two lessons is reported instead of one
#' definition silently replacing the other.
#'
#' @param root The dsa/r folder.
#' @return A named character vector: for every clashing name, the files that
#'   define it (comma-separated). Empty when every name is unique.
dsa_r_check_unique_names <- function(root) {
  owners <- list()
  for (relative in dsa_r_source_files(root)) {
    scratch <- new.env(parent = globalenv())
    sys.source(file.path(root, relative), envir = scratch, keep.source = FALSE)
    for (name in ls(scratch, all.names = TRUE)) owners[[name]] <- c(owners[[name]], relative)
  }
  clashes <- Filter(function(files) length(files) > 1L, owners)
  if (length(clashes) == 0L) return(character(0))
  vapply(clashes, paste, character(1), collapse = ", ")
}

local({
  # Find this file's folder: `source()` records the path in `ofile`.
  # Fall back to the working directory (e.g. when pasted into a console).
  this_file <- tryCatch(sys.frame(1)$ofile, error = function(e) NULL)
  root <- if (is.null(this_file)) getwd() else dirname(normalizePath(this_file))
  if (!file.exists(file.path(root, "load_all.R"))) {
    stop("load_all.R: cannot find the dsa/r folder; source() this file by its path or run it from dsa/r")
  }
  if (!requireNamespace("R6", quietly = TRUE)) stop("the R6 package is required: install.packages(\"R6\")")
  for (relative in dsa_r_source_files(root)) {
    sys.source(file.path(root, relative), envir = globalenv(), keep.source = FALSE)
  }
  # Remember the root so the test helpers can find ../fixtures.
  assign("DSA_R_ROOT", root, envir = globalenv())
})
