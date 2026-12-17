# Flyweight pattern: a forest with many trees. The data that many trees
# share, a TreeType (name, color, texture), is the intrinsic state; it is
# created only through a TreeFactory cache, so each distinct combination
# exists once and every tree of that kind references the same R6 object.
# A Tree keeps only its extrinsic state: x, y and that reference. A Forest
# plants trees through the factory and reports how much memory sharing saves.
#
# Behaviour matches fixtures/regression/flyweight.json.
#
# Author: Animesh Kumar Dubey

#' Bytes of a tree's coordinates in the cost model (x and y, 8 bytes each).
COORDINATE_BYTES <- 16
#' Bytes of one reference to a shared TreeType.
REFERENCE_BYTES <- 8

#' The flyweight: immutable intrinsic state shared by every tree of a kind.
#' Fields are private with getters only, so no tree can recolour every oak.
TreeType <- R6::R6Class(
  "TreeType",
  public = list(
    #' @description Create a type. Use TreeFactory$get_tree_type() instead,
    #'   or nothing is shared.
    #' @param name Kind of tree.
    #' @param color Colour.
    #' @param texture Bark texture.
    initialize = function(name, color, texture) {
      private$fields <- c(name = name, color = color, texture = texture)
    },
    #' @description Kind of tree, e.g. "Oak".
    #' @return String.
    name = function() private$fields[["name"]],
    #' @description Colour, e.g. "green".
    #' @return String.
    color = function() private$fields[["color"]],
    #' @description Bark texture, e.g. "rough".
    #' @return String.
    texture = function() private$fields[["texture"]],
    #' @description Render at a position supplied by the caller (extrinsic).
    #' @param x,y Whole-number coordinates.
    #' @return For example "Oak [green, rough] at (-3, 0)".
    draw = function(x, y) {
      sprintf("%s [%s, %s] at (%.0f, %.0f)", private$fields[["name"]], private$fields[["color"]],
              private$fields[["texture"]], x, y)
    },
    #' @description Size of the shared data in the cost model.
    #' @return Sum of the three field lengths.
    intrinsic_bytes = function() sum(nchar(private$fields, type = "bytes"))
  ),
  private = list(fields = NULL)
)

#' Creates each distinct TreeType once and returns the cached one afterwards.
TreeFactory <- R6::R6Class(
  "TreeFactory",
  public = list(
    #' @description Create an empty factory.
    initialize = function() {
      # Created here, not as a field default: a default environment would be
      # shared by every factory instance.
      private$cache <- new.env(parent = emptyenv())
      private$created <- list()
    },
    #' @description The shared type for these fields, created on first use.
    #'   A blank field raises blank_field_error before the cache is touched,
    #'   so a rejected call leaves nothing behind.
    #' @param name,color,texture Non-blank strings.
    #' @return TreeType.
    get_tree_type = function(name, color, texture) {
      values <- list(name = name, color = color, texture = texture)
      for (field in names(values)) {
        v <- values[[field]]
        if (!is.character(v) || length(v) != 1 || is.na(v) || !nzchar(trimws(v))) {
          stop(errorCondition(sprintf("tree-type %s must not be blank", field), class = "blank_field_error"))
        }
      }
      # Length-prefixed key: plain paste0(name, color, texture) would merge
      # ("ab", "c", "d") and ("a", "bc", "d") into one type.
      key <- paste(nchar(c(name, color, texture)), c(name, color, texture), sep = ":", collapse = "|")
      existing <- private$cache[[key]]
      if (!is.null(existing)) return(existing)
      type <- TreeType$new(name, color, texture)
      assign(key, type, envir = private$cache)
      private$created[[length(private$created) + 1]] <- type # creation order
      type
    },
    #' @description How many distinct types exist.
    #' @return Integer.
    type_count = function() length(private$created),
    #' @description The types in creation order.
    #' @return List of TreeType.
    types = function() private$created
  ),
  private = list(cache = NULL, created = NULL)
)

#' The context object: a position and a reference to the shared type.
Tree <- R6::R6Class(
  "Tree",
  public = list(
    #' @description Create a tree.
    #' @param x,y Coordinates.
    #' @param type The shared TreeType.
    initialize = function(x, y, type) {
      private$pos <- c(x, y)
      private$shared <- type
    },
    #' @description x coordinate.
    #' @return Number.
    x = function() private$pos[[1]],
    #' @description y coordinate.
    #' @return Number.
    y = function() private$pos[[2]],
    #' @description The shared TreeType.
    #' @return TreeType.
    type = function() private$shared,
    #' @description The shared type drawn at this tree's position.
    #' @return String.
    draw = function() private$shared$draw(private$pos[[1]], private$pos[[2]])
  ),
  private = list(pos = NULL, shared = NULL)
)

#' The client: plants trees whose types come from a factory.
Forest <- R6::R6Class(
  "Forest",
  public = list(
    #' @description Create an empty forest.
    #' @param factory A TreeFactory to share with other forests; NULL makes
    #'   a new one.
    initialize = function(factory = NULL) {
      private$tree_factory <- if (is.null(factory)) TreeFactory$new() else factory
      private$trees <- list()
    },
    #' @description The factory this forest uses.
    #' @return TreeFactory.
    factory = function() private$tree_factory,
    #' @description Plant a tree (blank field: blank_field_error, nothing planted).
    #' @param x,y Whole-number coordinates.
    #' @param name,color,texture Tree-type fields.
    #' @return The new Tree (invisibly).
    plant_tree = function(x, y, name, color, texture) {
      tree <- Tree$new(x, y, private$tree_factory$get_tree_type(name, color, texture))
      private$trees[[length(private$trees) + 1]] <- tree
      invisible(tree)
    },
    #' @description Trees planted.
    #' @return Integer.
    tree_count = function() length(private$trees),
    #' @description Distinct types in the factory (every forest's, if shared).
    #' @return Integer.
    type_count = function() private$tree_factory$type_count(),
    #' @description One line per tree, in planting order.
    #' @return Character vector.
    draw = function() vapply(private$trees, function(t) t$draw(), character(1)),
    #' @description The cost model with and without sharing.
    #' @return list(with_flyweight, without_flyweight, saved); `saved` is
    #'   negative while little is shared.
    memory_estimate = function() {
      shared <- sum(vapply(private$tree_factory$types(), function(t) t$intrinsic_bytes(), numeric(1)))
      with_fw <- length(private$trees) * (COORDINATE_BYTES + REFERENCE_BYTES) + shared
      without <- sum(vapply(private$trees, function(t) COORDINATE_BYTES + t$type()$intrinsic_bytes(), numeric(1)))
      list(with_flyweight = with_fw, without_flyweight = without, saved = without - with_fw)
    }
  ),
  private = list(tree_factory = NULL, trees = NULL)
)

# ---- Demo: run this file as a script ---------------------------------------

#' Demo of the Flyweight lesson: runs only when this file is executed.
#'
#' Plants many trees in a Forest; trees of the same kind share one TreeType
#' from the TreeFactory, and memory_estimate() shows the saving.
#'
#' Run it from designpatterns/r (any working directory works):
#'   Rscript structural/flyweight/flyweight.R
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

  cat("== Flyweight ==\n")
  forest <- Forest$new()
  for (i in 0:5) forest$plant_tree(i * 10, i * 5, "Oak", "green", "rough")
  for (i in 0:3) forest$plant_tree(i * 7, 100, "Birch", "white", "smooth")
  forest$plant_tree(50, 50, "Oak", "red", "rough") # a new colour is a new type
  show("tree_count / type_count", c(forest$tree_count(), forest$type_count()))
  show("draw()[1]", forest$draw()[1])
  show("draw()[11]", forest$draw()[11])
  # 11 trees store only x, y and a reference; the 3 types are stored once.
  m <- forest$memory_estimate()
  show("memory_estimate() with / without / saved (bytes)", c(m$with_flyweight, m$without_flyweight, m$saved))
  f <- forest$factory()
  # The factory hands back the very same object for the same intrinsic state.
  show("get_tree_type('Oak','green','rough') twice, identical?",
       identical(f$get_tree_type("Oak", "green", "rough"), f$get_tree_type("Oak", "green", "rough")))
  # Edge case: values that would collide if keys were simply pasted together.
  show("('ab','c','d') vs ('a','bc','d') are different types?",
       !identical(f$get_tree_type("ab", "c", "d"), f$get_tree_type("a", "bc", "d")))
  show("get_tree_type('Oak', '', 'rough')", attempt(f$get_tree_type("Oak", "", "rough")))
})
