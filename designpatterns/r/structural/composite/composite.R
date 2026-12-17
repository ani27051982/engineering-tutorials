# Composite pattern: a small file system. File (a leaf with a size in bytes)
# and Directory (a composite with children) share one Node interface, so code
# that asks for a size, a file count, a search or a listing never needs to
# know whether it holds one file or a whole tree.
#
# R6 objects are references, so a node added to a directory is the same
# object the caller still holds, and identity is checked with identical().
# Behaviour matches fixtures/regression/composite.json.
#
# Author: Animesh Kumar Dubey

# A name must be non-blank and must not contain "/" (it would make paths
# ambiguous).
check_node_name <- function(name) {
  if (!is.character(name) || length(name) != 1 || is.na(name) || !nzchar(trimws(name)) ||
      grepl("/", name, fixed = TRUE)) {
    stop(errorCondition(sprintf("invalid node name '%s'", paste(name, collapse = "")),
                        class = "invalid_node_error"))
  }
  name
}

# Extension = text after the LAST dot. No dot, or only a leading dot
# (".txt"), means no extension (NA).
node_extension <- function(name) {
  dots <- gregexpr(".", name, fixed = TRUE)[[1]]
  last <- max(dots)
  if (last <= 1) NA_character_ else substring(name, last + 1)
}

# Sizes are doubles: R integers overflow at 2^31 - 1 (about 2 GB), which a
# directory total can exceed. "%.0f" prints them without a decimal point.
format_bytes <- function(n) sprintf("%.0f", n)

#' The component: what files and directories have in common.
Node <- R6::R6Class(
  "Node",
  public = list(
    #' @description Create a node (called by File / Directory).
    #' @param name Non-blank name without "/".
    initialize = function(name) private$node_name <- check_node_name(name),
    #' @description The node's own name (not a path).
    #' @return String.
    name = function() private$node_name,
    #' @description TRUE for a Directory.
    #' @return Logical.
    is_directory = function() FALSE,
    #' @description Size in bytes (a directory: the sum of its children).
    #' @return Number.
    size = function() stop("size() is abstract"),
    #' @description 1 for a file; the number of files below a directory.
    #' @return Number.
    file_count = function() stop("file_count() is abstract"),
    #' @description Children sorted by name (a file has none).
    #' @return List of Nodes.
    children = function() list(),
    #' @description Paths of the files whose extension is `ext` (no dot,
    #'   case-sensitive), in listing order, starting with this node's name.
    #' @param ext Extension, e.g. "txt".
    #' @return Character vector, e.g. "home/notes/todo.txt".
    find_by_extension = function(ext) stop("find_by_extension() is abstract"),
    #' @description One line per node in pre-order, two spaces per level.
    #' @return Character vector.
    listing = function() stop("listing() is abstract"),
    #' @description Attach a child (see File / Directory).
    #' @param child A Node.
    #' @return Nothing (invisible NULL).
    add = function(child) stop("add() is abstract"),
    #' @description Whether the node is already inside a directory.
    #' @return Logical.
    has_parent = function() private$attached,
    #' @description Whether `node` is this very node (identity, not an equal
    #'   name) or somewhere below it.
    #' @param node A Node.
    #' @return Logical.
    contains = function(node) {
      if (identical(node, self)) return(TRUE)
      for (child in self$children()) if (child$contains(node)) return(TRUE)
      FALSE
    },
    #' @description Mark as attached. Called by Directory$add() only, after
    #'   every check passed.
    #' @return Nothing (invisible NULL).
    mark_attached = function() invisible(private$attached <- TRUE)
  ),
  private = list(node_name = NULL, attached = FALSE)
)

#' The leaf.
File <- R6::R6Class(
  "File",
  inherit = Node,
  public = list(
    #' @description Create a file. A negative or non-numeric size raises
    #'   invalid_node_error.
    #' @param name Non-blank name without "/".
    #' @param size_bytes Size, >= 0.
    initialize = function(name, size_bytes) {
      super$initialize(name)
      if (!is.numeric(size_bytes) || length(size_bytes) != 1 || is.na(size_bytes) ||
          size_bytes < 0 || size_bytes != round(size_bytes)) {
        stop(errorCondition(sprintf("file size must be a whole number >= 0, got %s", format(size_bytes)),
                            class = "invalid_node_error"))
      }
      private$bytes <- as.numeric(size_bytes)
    },
    #' @description The file's own size.
    #' @return Number.
    size = function() private$bytes,
    #' @description Always 1.
    #' @return Number.
    file_count = function() 1,
    #' @description A file cannot have children: always not_a_directory_error.
    #'   Keeping add() on Node (the "transparent" composite) spares callers
    #'   a type check.
    #' @param child Ignored.
    #' @return Never returns.
    add = function(child) {
      stop(errorCondition(sprintf("%s is a file and cannot have children", private$node_name),
                          class = "not_a_directory_error"))
    },
    #' @description The file's own name when its extension is `ext`.
    #' @param ext Extension without the dot.
    #' @return Character vector of length 0 or 1.
    find_by_extension = function(ext) {
      e <- node_extension(private$node_name)
      if (!is.na(e) && identical(e, ext)) private$node_name else character()
    },
    #' @description The single line "<name> (<size> B)".
    #' @return String.
    listing = function() sprintf("%s (%s B)", private$node_name, format_bytes(private$bytes))
  ),
  private = list(bytes = 0)
)

#' The composite: it answers every question by asking its children.
Directory <- R6::R6Class(
  "Directory",
  inherit = Node,
  public = list(
    #' @description Create an empty directory.
    #' @param name Non-blank name without "/".
    initialize = function(name) {
      super$initialize(name)
      private$kids <- list()
    },
    #' @description Always TRUE.
    #' @return Logical.
    is_directory = function() TRUE,
    #' @description Children sorted by name in code point order (radix sort
    #'   is locale-independent: "Build" < "README" < "app.bin" everywhere).
    #'   A new list, so callers cannot bypass add().
    #' @return List of Nodes.
    children = function() {
      if (length(private$kids) == 0) return(list())
      names <- vapply(private$kids, function(k) k$name(), character(1))
      private$kids[order(names, method = "radix")]
    },
    #' @description Sum of the children's sizes (0 when empty).
    #' @return Number.
    size = function() sum(vapply(private$kids, function(k) k$size(), numeric(1))),
    #' @description Number of files below (directories are not counted).
    #' @return Number.
    file_count = function() sum(vapply(private$kids, function(k) k$file_count(), numeric(1))),
    #' @description Attach `child`. Checks, in order, and a failure changes
    #'   nothing: the child must not be this directory or contain it (a cycle),
    #'   must not have a parent yet, and its name must be free here. All three
    #'   raise tree_error.
    #' @param child A Node.
    #' @return Nothing (invisible NULL).
    add = function(child) {
      if (!inherits(child, "Node")) stop("child must be a Node")
      # Checking only identical(child, self) is not enough: adding an
      # ancestor also closes a cycle and size() would recurse forever.
      if (child$contains(self)) {
        stop(errorCondition(sprintf("adding %s would make %s contain itself", child$name(), private$node_name),
                            class = "tree_error"))
      }
      if (child$has_parent()) {
        stop(errorCondition(sprintf("%s is already inside a directory", child$name()), class = "tree_error"))
      }
      for (k in private$kids) {
        if (identical(k$name(), child$name())) {
          stop(errorCondition(sprintf("%s already has a child named %s", private$node_name, child$name()),
                              class = "tree_error"))
        }
      }
      private$kids[[length(private$kids) + 1]] <- child
      child$mark_attached()
      invisible(NULL)
    },
    #' @description Matching file paths below this directory, each starting
    #'   with this directory's name. Each child answers relative to itself and
    #'   the directory only prefixes its own name: the recursion needs nothing
    #'   but the public Node interface.
    #' @param ext Extension without the dot.
    #' @return Character vector.
    find_by_extension = function(ext) {
      found <- as.character(unlist(lapply(self$children(), function(k) k$find_by_extension(ext)), use.names = FALSE))
      # paste0("dir/", character()) would return "dir/", not character().
      if (length(found) == 0) character() else paste0(private$node_name, "/", found)
    },
    #' @description This directory's line, then every child's listing
    #'   indented by two more spaces.
    #' @return Character vector.
    listing = function() {
      below <- as.character(unlist(lapply(self$children(), function(k) k$listing()), use.names = FALSE))
      c(sprintf("%s/ (%s B)", private$node_name, format_bytes(self$size())),
        if (length(below) == 0) character() else paste0("  ", below))
    }
  ),
  private = list(kids = NULL)
)

# ---- Demo: run this file as a script ---------------------------------------

#' Demo of the Composite lesson: runs only when this file is executed.
#'
#' Builds a small directory tree from File leaves and Directory composites and
#' asks the root for size, file count, a search and a listing, plus tree errors.
#'
#' Run it from designpatterns/r (any working directory works):
#'   Rscript structural/composite/composite.R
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

  cat("== Composite ==\n")
  root <- Directory$new("project")
  src <- Directory$new("src")
  docs <- Directory$new("docs")
  root$add(src); root$add(docs); root$add(File$new("README.md", 1200))
  src$add(File$new("main.R", 3400)); src$add(File$new("utils.R", 800))
  docs$add(File$new("guide.md", 5000))
  # The same calls work on a leaf and on the whole tree.
  show("main.R: size / file_count", c(src$children()[[1]]$size(), src$children()[[1]]$file_count()))
  show("project: size / file_count", c(root$size(), root$file_count()))
  show("project$find_by_extension('md')", root$find_by_extension("md"))
  show("length(project$find_by_extension('py'))", length(root$find_by_extension("py")))
  cat("project$listing() ->\n"); cat(paste0("  ", root$listing()), sep = "\n")
  show("empty Directory('tmp')$listing()", Directory$new("tmp")$listing())
  # Error paths: a cycle, a file with children, and a bad name.
  show("src$add(project) (would be a cycle)", attempt(src$add(root)))
  show("File('a.txt')$add(...)", attempt(File$new("a.txt", 1)$add(File$new("b.txt", 1))))
  show("File('a/b', 1)", attempt(File$new("a/b", 1)))
})
