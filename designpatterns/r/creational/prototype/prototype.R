# Prototype pattern: create new objects by copying a fully configured
# "prototype" instead of building them from scratch.
#
# The whole difficulty of Prototype is the *depth* of the copy. R6 objects
# are reference objects (environments), and R6's built-in clone():
#   * clone()            copies the top-level object only; R6 fields still
#                        point at the same nested objects (shallow).
#   * clone(deep = TRUE) also clones fields that are themselves R6 objects,
#                        BUT NOT R6 objects stored inside a plain list.
# Document keeps its sections in a list of Section R6 objects, so we supply a
# private deep_clone() that walks that list. R6 reserves the name `clone`, so
# the public entry point is Document$copy(), which always deep-copies.
#
# Author: Animesh Kumar Dubey

#' A mutable section of a document: a heading and a vector of paragraphs.
Section <- R6::R6Class(
  "Section",
  public = list(
    #' @field heading Section heading.
    heading = NULL,
    #' @field paragraphs Character vector of paragraphs.
    paragraphs = NULL,

    #' @description Create a section.
    #' @param heading Heading text.
    #' @param paragraphs Character vector, may be empty.
    initialize = function(heading, paragraphs = character()) {
      self$heading <- heading
      self$paragraphs <- paragraphs
    },

    #' @description Append a paragraph (mutates in place).
    #' @param text Paragraph text.
    #' @return The section, invisibly.
    add_paragraph = function(text) {
      self$paragraphs <- c(self$paragraphs, text)
      invisible(self)
    }
  )
)

#' A document made of nested mutable sections plus tags and metadata.
Document <- R6::R6Class(
  "Document",
  public = list(
    #' @field title Document title.
    title = NULL,
    #' @field sections List of Section objects.
    sections = NULL,
    #' @field tags Character vector of tags.
    tags = NULL,
    #' @field metadata Environment of key/value metadata (reference object,
    #'   deliberately, so the deep copy has to handle it too).
    metadata = NULL,

    #' @description Create a document.
    #' @param title Title.
    #' @param sections List of Section objects.
    #' @param tags Character vector.
    initialize = function(title, sections = list(), tags = character()) {
      self$title <- title
      self$sections <- sections
      self$tags <- tags
      self$metadata <- new.env(parent = emptyenv())
    },

    #' @description Add a section (mutates in place).
    #' @param section A Section.
    #' @return The document, invisibly.
    add_section = function(section) {
      self$sections[[length(self$sections) + 1]] <- section
      invisible(self)
    },

    #' @description Deep copy: the result shares no mutable state with self.
    #' @return A new Document.
    copy = function() self$clone(deep = TRUE),

    #' @description Section headings in order (handy in tests).
    #' @return Character vector.
    headings = function() vapply(self$sections, function(s) s$heading, character(1))
  ),
  private = list(
    # Called by clone(deep = TRUE) once per field. R6 passes the field name
    # and the current value; we return what the copy should hold.
    deep_clone = function(name, value) {
      if (name == "sections") {
        lapply(value, function(s) s$clone(deep = TRUE))
      } else if (name == "metadata") {
        # Environments are references too: copy their contents.
        as.environment(as.list(value, all.names = TRUE))
      } else if (inherits(value, "R6")) {
        value$clone(deep = TRUE)
      } else {
        value # atomic vectors and plain lists are copied on modify by R
      }
    }
  )
)

#' Registry of named prototypes; create() hands out deep copies.
#'
#' The registry keeps its own private copy of each prototype so that later
#' changes to the object passed to register() do not alter the template.
PrototypeRegistry <- R6::R6Class(
  "PrototypeRegistry",
  public = list(
    #' @description Store a prototype under a name (replaces any existing).
    #' @param name Template name.
    #' @param prototype Object with a copy() method (e.g. Document).
    #' @return The registry, invisibly.
    register = function(name, prototype) {
      if (!is.function(prototype$copy)) stop("prototype must have a copy() method")
      private$items[[name]] <- prototype$copy()
      invisible(self)
    },

    #' @description New independent object cloned from a prototype.
    #' @param name Template name.
    #' @return A deep copy of the registered prototype.
    create = function(name) {
      proto <- private$items[[name]]
      if (is.null(proto)) {
        stop(errorCondition(sprintf("no prototype named '%s'", name), class = "unknown_prototype_error"))
      }
      proto$copy()
    },

    #' @description Registered template names, sorted.
    #' @return Character vector.
    # radix = byte order, independent of the locale; it does not accept the NULL
    # that names() gives for an empty registry.
    names = function() {
      if (length(private$items) == 0) character() else sort(names(private$items), method = "radix")
    }
  ),
  private = list(items = list())
)

# ---- Demo: run this file as a script ---------------------------------------

#' Demo of the Prototype lesson: runs only when this file is executed.
#'
#' Copies a configured Document with copy() and shows that the copy is deep
#' (sections and metadata are independent), then uses a PrototypeRegistry.
#'
#' Run it from designpatterns/r (any working directory works):
#'   Rscript creational/prototype/prototype.R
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

  cat("== Prototype ==\n")
  base <- Document$new("Report template", tags = c("draft"))
  base$add_section(Section$new("Summary", "Write the summary here."))
  base$add_section(Section$new("Details"))
  assign("owner", "team-a", envir = base$metadata)
  show("base$headings()", base$headings())
  copy <- base$copy()
  copy$title <- "Q3 report"
  copy$sections[[1]]$add_paragraph("Revenue grew 4%.")
  assign("owner", "team-b", envir = copy$metadata)
  # The copy got its own Section objects and its own metadata environment.
  show("copy: title / paragraphs in section 1", c(copy$title, length(copy$sections[[1]]$paragraphs)))
  show("base after editing copy: title / paragraphs in section 1",
       c(base$title, length(base$sections[[1]]$paragraphs)))
  show("owner in base / copy", c(get("owner", base$metadata), get("owner", copy$metadata)))
  # Contrast: a plain clone() is shallow and shares the Section objects.
  shallow <- base$clone()
  show("base$clone() shares section objects?", identical(shallow$sections[[1]], base$sections[[1]]))
  registry <- PrototypeRegistry$new()
  registry$register("report", base)
  registry$register("memo", Document$new("Memo", list(Section$new("To"))))
  show("registry$names()", registry$names())
  show("registry$create('memo')$headings()", registry$create("memo")$headings())
  show("registry$create('invoice')", attempt(registry$create("invoice")))
})
