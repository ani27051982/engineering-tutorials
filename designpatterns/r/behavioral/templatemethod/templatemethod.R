# Template Method pattern: a data exporter. DataExporter$export(rows) is the
# template: it fixes the order of the steps once, for every format:
#
#   check rows -> open -> header hook -> format_row per row -> footer hook -> close
#
# Subclasses (R6 `inherit = DataExporter`) only fill in the steps:
# format_row() is the primitive operation (abstract), header_lines() and
# footer_lines() are hooks whose default writes nothing. A hook that returns
# no lines counts as a skipped step and is not logged.
#
# R6 has no `final` methods, so a subclass could override export(); the base
# class keeps the whole algorithm in export() and the subclasses in this file
# never touch it. Results match fixtures/regression/templatemethod.json.
#
# Author: Animesh Kumar Dubey

#' Signal an export error with a specific class (all share `export_error`).
#'
#' @param message Text.
#' @param class Specific condition class.
#' @return Never returns.
export_error <- function(message, class) {
  stop(errorCondition(message, class = c(class, "export_error")))
}

#' Turn a row or column list (as read from JSON) into a character vector.
#'
#' @param x Character vector or list of strings.
#' @return Character vector (character(0) when empty).
as_cells <- function(x) as.character(unlist(x))

#' Abstract exporter: owns the template, subclasses fill in the steps.
DataExporter <- R6::R6Class(
  "DataExporter",
  public = list(
    #' @field columns Column names (character vector, never empty).
    columns = NULL,
    #' @description Store the columns.
    #' @param columns Character vector or list of strings; must not be empty.
    initialize = function(columns) {
      columns <- as_cells(columns)
      if (length(columns) == 0) export_error("at least one column is required", "no_columns_error")
      self$columns <- columns
    },
    #' @description Header hook. Default: no lines, so the step is skipped.
    #' @param columns Character vector.
    #' @return Character vector of lines.
    header_lines = function(columns) character(0),
    #' @description Primitive operation: one output line for one row.
    #' @param row Character vector.
    #' @return One string.
    format_row = function(row) stop("format_row() is abstract"),
    #' @description Footer hook. Default: no lines, so the step is skipped.
    #' @param row_count Number of rows written.
    #' @return Character vector of lines.
    footer_lines = function(row_count) character(0),
    #' @description The template method. Do not override it.
    #' @param rows List of rows (each a character vector or list of strings).
    #' @return list(lines = character, steps = character).
    export = function(rows) {
      rows <- lapply(rows, as_cells)
      # Check every row before "open": finding a bad row halfway would leave
      # a half-written file behind.
      for (i in seq_along(rows)) {
        if (length(rows[[i]]) != length(self$columns)) {
          export_error(sprintf("row %d has %d cells, expected %d", i, length(rows[[i]]), length(self$columns)),
                       "row_width_error")
        }
      }
      # Each call starts a fresh result, so an exporter can be reused.
      lines <- character(0)
      steps <- "open"
      header <- self$header_lines(self$columns)
      if (length(header) > 0) {
        steps <- c(steps, "header")
        lines <- c(lines, header)
      }
      for (i in seq_along(rows)) {
        steps <- c(steps, sprintf("row:%d", i))
        lines <- c(lines, self$format_row(rows[[i]]))
      }
      footer <- self$footer_lines(length(rows))
      if (length(footer) > 0) {
        steps <- c(steps, "footer")
        lines <- c(lines, footer)
      }
      list(lines = lines, steps = c(steps, "close"))
    }
  )
)

#' Quote CSV fields the RFC 4180 way: a value containing a comma, a double
#' quote, CR or LF is wrapped in quotes and its quotes are doubled.
#'
#' @param value Character vector.
#' @return Character vector of the same length.
#' @examples
#' csv_field('say "hi"') # "\"say \"\"hi\"\"\""
csv_field <- function(value) {
  needs <- grepl("[,\"\r\n]", value)
  value[needs] <- paste0("\"", gsub("\"", "\"\"", value[needs], fixed = TRUE), "\"")
  value
}

#' Comma-separated values with an optional header line and no footer.
CsvExporter <- R6::R6Class(
  "CsvExporter",
  inherit = DataExporter,
  public = list(
    #' @field include_header Whether the header hook writes the column line.
    include_header = TRUE,
    #' @description Create a CSV exporter.
    #' @param columns Column names.
    #' @param include_header FALSE skips the header step.
    initialize = function(columns, include_header = TRUE) {
      super$initialize(columns)
      self$include_header <- isTRUE(include_header)
    },
    #' @description The columns as one CSV line, unless include_header is FALSE.
    #' @param columns Character vector.
    #' @return Character vector.
    header_lines = function(columns) {
      if (self$include_header) self$format_row(columns) else character(0)
    },
    #' @description Join the quoted fields with commas.
    #' @param row Character vector.
    #' @return One string.
    format_row = function(row) paste(csv_field(row), collapse = ",")
  )
)

#' Escape a Markdown table cell: "|" becomes "\|" and a line break "<br>".
#'
#' @param value Character vector.
#' @return Character vector.
markdown_cell <- function(value) {
  gsub("\n", "<br>", gsub("|", "\\|", value, fixed = TRUE), fixed = TRUE)
}

#' A GitHub-style Markdown table with a row-count footer.
MarkdownTableExporter <- R6::R6Class(
  "MarkdownTableExporter",
  inherit = DataExporter,
  public = list(
    #' @description The column line and the "| --- |" separator.
    #' @param columns Character vector.
    #' @return Two lines.
    header_lines = function(columns) {
      c(private$line(columns), private$line(rep("---", length(columns))))
    },
    #' @description One table line.
    #' @param row Character vector.
    #' @return One string.
    format_row = function(row) private$line(row),
    #' @description A blank line and "_N rows_" ("_1 row_" for one).
    #' @param row_count Number of rows.
    #' @return Two lines.
    footer_lines = function(row_count) {
      # The blank line ends the table: in GitHub Markdown a text line right
      # under a table would be read as one more row.
      c("", sprintf("_%d %s_", row_count, if (row_count == 1) "row" else "rows"))
    }
  ),
  private = list(
    line = function(cells) paste0("| ", paste(markdown_cell(cells), collapse = " | "), " |")
  )
)

#' Build an exporter by format name.
#'
#' @param format "csv", "csv_no_header" or "markdown".
#' @param columns Column names.
#' @return A DataExporter.
#' @examples
#' create_exporter("csv", c("name", "note"))$export(list(c("Smith, Ann", "ok")))$lines
create_exporter <- function(format, columns) {
  switch(format,
    csv = CsvExporter$new(columns),
    csv_no_header = CsvExporter$new(columns, include_header = FALSE),
    markdown = MarkdownTableExporter$new(columns),
    export_error(sprintf("unknown export format '%s'", format), "unknown_format_error")
  )
}

# ---- Demo: run this file as a script ---------------------------------------

#' Demo of the Template Method lesson: runs only when this file is executed.
#'
#' Exports the same rows as CSV (with and without a header) and as a Markdown
#' table; export() fixes the steps, the subclasses only fill them in.
#'
#' Run it from designpatterns/r (any working directory works):
#'   Rscript behavioral/templatemethod/templatemethod.R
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

  cat("== Template Method ==\n")
  columns <- c("sku", "name", "price")
  rows <- list(c("A1", "Pen", "1.50"), c("B2", "Notebook, A5", "3.20"))
  print_lines <- function(lines) cat(paste0("  ", lines), sep = "\n")
  for (format in c("csv", "csv_no_header", "markdown")) {
    result <- create_exporter(format, columns)$export(rows)
    # The steps log shows the fixed skeleton; skipped hooks are not logged.
    show(sprintf("create_exporter('%s')$export(rows) steps", format), paste(result$steps, collapse = " > "))
    print_lines(result$lines)
  }
  # Edge case: no rows still runs header and footer hooks.
  show("markdown export(list()) steps", paste(create_exporter("markdown", columns)$export(list())$steps, collapse = " > "))
  show("export a row with 2 of 3 cells", attempt(create_exporter("csv", columns)$export(list(c("A1", "Pen")))))
  show("create_exporter('xml', columns)", attempt(create_exporter("xml", columns)))
})
