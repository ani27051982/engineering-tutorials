# Abstract Factory pattern: one interface creates a whole *family* of related
# objects. A UI kit has two themes: WidgetFactory has one creation method per
# product (create_button, create_checkbox); LightThemeFactory and
# DarkThemeFactory each make only products of their own theme. The client
# (LoginDialog) receives one factory and builds every widget through it, so it
# can never put a light button next to a dark checkbox.
#
# Renderings are plain text and match fixtures/regression/abstractfactory.json:
# "[Light Button: OK]", "[Dark Checkbox: x Remember me]" ("x" ticked, "_" not).
#
# Author: Animesh Kumar Dubey

# Labels are kept verbatim (what the caller passed is what the user sees);
# only a label that would render as nothing is refused.
check_widget_label <- function(label) {
  if (!is.character(label) || length(label) != 1 || is.na(label) || !nzchar(trimws(label))) {
    stop(errorCondition("a widget label must not be blank", class = "blank_label_error"))
  }
  label
}

#' Abstract product A: a button. Concrete families only fix the theme.
Button <- R6::R6Class(
  "Button",
  public = list(
    #' @description Create a button (called by a factory).
    #' @param label Non-blank text, kept verbatim.
    initialize = function(label) private$text <- check_widget_label(label),
    #' @description The family this widget belongs to.
    #' @return "light" or "dark".
    theme = function() stop("theme() is abstract"),
    #' @description The label exactly as given.
    #' @return String.
    label = function() private$text,
    #' @description Render as text.
    #' @return For example "[Light Button: OK]".
    render = function() sprintf("[%s Button: %s]", theme_title(self$theme()), private$text)
  ),
  private = list(text = NULL)
)

#' Abstract product B: a checkbox.
Checkbox <- R6::R6Class(
  "Checkbox",
  public = list(
    #' @description Create a checkbox (called by a factory).
    #' @param label Non-blank text, kept verbatim.
    #' @param checked Whether it starts ticked.
    initialize = function(label, checked = FALSE) {
      private$text <- check_widget_label(label)
      private$checked <- isTRUE(checked)
    },
    #' @description The family this widget belongs to.
    #' @return "light" or "dark".
    theme = function() stop("theme() is abstract"),
    #' @description The label exactly as given.
    #' @return String.
    label = function() private$text,
    #' @description Whether the box is ticked.
    #' @return Logical.
    is_checked = function() private$checked,
    #' @description Flip the ticked state.
    #' @return Nothing (invisible NULL).
    toggle = function() {
      private$checked <- !private$checked
      invisible(NULL)
    },
    #' @description Render as text.
    #' @return For example "[Dark Checkbox: x Remember me]".
    render = function() {
      sprintf("[%s Checkbox: %s %s]", theme_title(self$theme()), if (private$checked) "x" else "_", private$text)
    }
  ),
  private = list(text = NULL, checked = FALSE)
)

# "light" -> "Light".
theme_title <- function(theme) paste0(toupper(substr(theme, 1, 1)), substring(theme, 2))

#' The light family's button.
LightButton <- R6::R6Class("LightButton", inherit = Button, public = list(
  #' @description Always "light".
  #' @return String.
  theme = function() "light"
))

#' The dark family's button.
DarkButton <- R6::R6Class("DarkButton", inherit = Button, public = list(
  #' @description Always "dark".
  #' @return String.
  theme = function() "dark"
))

#' The light family's checkbox.
LightCheckbox <- R6::R6Class("LightCheckbox", inherit = Checkbox, public = list(
  #' @description Always "light".
  #' @return String.
  theme = function() "light"
))

#' The dark family's checkbox.
DarkCheckbox <- R6::R6Class("DarkCheckbox", inherit = Checkbox, public = list(
  #' @description Always "dark".
  #' @return String.
  theme = function() "dark"
))

#' The abstract factory: one creation method per product. Every product a
#' factory returns belongs to the factory's theme.
WidgetFactory <- R6::R6Class(
  "WidgetFactory",
  public = list(
    #' @description The theme of every product this factory makes.
    #' @return String.
    theme = function() stop("theme() is abstract"),
    #' @description A button of this theme (blank label: blank_label_error).
    #' @param label Button text.
    #' @return A Button.
    create_button = function(label) stop("create_button() is abstract"),
    #' @description A checkbox of this theme (blank label: blank_label_error).
    #' @param label Checkbox text.
    #' @param checked Whether it starts ticked.
    #' @return A Checkbox.
    create_checkbox = function(label, checked = FALSE) stop("create_checkbox() is abstract")
  )
)

#' Makes only light widgets.
LightThemeFactory <- R6::R6Class("LightThemeFactory", inherit = WidgetFactory, public = list(
  #' @description Always "light".
  #' @return String.
  theme = function() "light",
  #' @description A LightButton.
  #' @param label Button text.
  #' @return LightButton.
  create_button = function(label) LightButton$new(label),
  #' @description A LightCheckbox.
  #' @param label Checkbox text.
  #' @param checked Whether it starts ticked.
  #' @return LightCheckbox.
  create_checkbox = function(label, checked = FALSE) LightCheckbox$new(label, checked)
))

#' Makes only dark widgets.
DarkThemeFactory <- R6::R6Class("DarkThemeFactory", inherit = WidgetFactory, public = list(
  #' @description Always "dark".
  #' @return String.
  theme = function() "dark",
  #' @description A DarkButton.
  #' @param label Button text.
  #' @return DarkButton.
  create_button = function(label) DarkButton$new(label),
  #' @description A DarkCheckbox.
  #' @param label Checkbox text.
  #' @param checked Whether it starts ticked.
  #' @return DarkCheckbox.
  create_checkbox = function(label, checked = FALSE) DarkCheckbox$new(label, checked)
))

#' The known theme names, sorted.
#'
#' @return c("dark", "light").
themes <- function() c("dark", "light")

#' The factory for a theme name: the one place where a configuration string
#' becomes a concrete family. The name is trimmed and compared
#' case-insensitively ("  Dark " works).
#'
#' @param theme Theme name.
#' @return A WidgetFactory.
#' @examples
#' factory_for("dark")$create_button("OK")$render()  # "[Dark Button: OK]"
factory_for <- function(theme) {
  key <- if (is.character(theme) && length(theme) == 1 && !is.na(theme)) tolower(trimws(theme)) else ""
  # No fallback to a default theme: a configuration typo must fail loudly.
  switch(key,
    light = LightThemeFactory$new(),
    dark = DarkThemeFactory$new(),
    stop(errorCondition(
      sprintf("unknown theme '%s'; known: %s", paste(theme, collapse = ""), paste(themes(), collapse = ", ")),
      class = "unknown_theme_error"
    ))
  )
}

#' The client: a login form built entirely through one factory. It only uses
#' the abstract interfaces, never a concrete widget class.
LoginDialog <- R6::R6Class(
  "LoginDialog",
  public = list(
    #' @description Build the dialog's widgets through `factory`.
    #' @param factory A WidgetFactory.
    initialize = function(factory) {
      if (!inherits(factory, "WidgetFactory")) stop("factory must be a WidgetFactory")
      private$factory <- factory
      private$remember <- factory$create_checkbox("Remember me", FALSE)
      private$log_in <- factory$create_button("Log in")
      private$cancel <- factory$create_button("Cancel")
    },
    #' @description The theme of the factory the dialog was built with.
    #' @return String.
    theme = function() private$factory$theme(),
    #' @description Flip the "Remember me" checkbox.
    #' @return Nothing (invisible NULL).
    toggle_remember = function() private$remember$toggle(),
    #' @description The checkbox, the "Log in" button and the "Cancel" button.
    #' @return Character vector of three lines.
    render = function() c(private$remember$render(), private$log_in$render(), private$cancel$render())
  ),
  private = list(factory = NULL, remember = NULL, log_in = NULL, cancel = NULL)
)

# ---- Demo: run this file as a script ---------------------------------------

#' Demo of the Abstract Factory lesson: runs only when this file is executed.
#'
#' Builds the same LoginDialog with the light and the dark factory, so every
#' widget in one dialog has the same theme, and shows the unknown-theme error.
#'
#' Run it from designpatterns/r (any working directory works):
#'   Rscript creational/abstractfactory/abstractfactory.R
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

  cat("== Abstract Factory ==\n")
  show("themes()", themes())
  for (t in themes()) {
    dialog <- LoginDialog$new(factory_for(t))
    show(sprintf("LoginDialog(factory_for('%s'))$render()", t), dialog$render())
  }
  f <- factory_for(" Light ") # case and surrounding spaces are forgiven
  box <- f$create_checkbox("Subscribe")
  box$toggle()
  show("factory_for(' Light ')$create_checkbox('Subscribe'), toggled", box$render())
  dark <- LoginDialog$new(factory_for("dark"))
  dark$toggle_remember()
  show("dark dialog after toggle_remember(), first widget", dark$render()[1])
  # Error paths: no silent fallback theme, and blank labels are refused.
  show("factory_for('blue')", attempt(factory_for("blue")))
  show("create_button('   ')", attempt(f$create_button("   ")))
})
