# Factory Method pattern: callers ask for a notifier by channel name and get
# back an object with a common send(to, message) method, without knowing which
# concrete class was built. New channels are added by registering a
# constructor, not by editing an if/else chain in every caller.
#
# Author: Animesh Kumar Dubey

#' Abstract notifier: the common interface of every product the factory makes.
#'
#' Subclasses override `channel` and `format_message()`. `send()` validates
#' the input once, here, so every channel gets the same checks for free
#' (Template Method inside a Factory Method product).
Notifier <- R6::R6Class(
  "Notifier",
  public = list(
    #' @field channel Channel name, e.g. "email".
    channel = NA_character_,

    #' @description Send a message and return the formatted delivery line.
    #' @param to Recipient (non-empty string).
    #' @param message Message body (string).
    #' @return A string such as `"[EMAIL] to=alice@example.com: Hi"`.
    send = function(to, message) {
      if (!is.character(to) || length(to) != 1 || is.na(to) || !nzchar(to)) {
        stop(errorCondition("recipient must be a non-empty string", class = "invalid_recipient_error"))
      }
      if (!is.character(message) || length(message) != 1 || is.na(message)) {
        stop("message must be a single string")
      }
      private$format_message(to, message)
    }
  ),
  private = list(
    # Abstract: concrete notifiers must override this.
    format_message = function(to, message) stop("format_message() is abstract")
  )
)

#' Email notifier.
EmailNotifier <- R6::R6Class(
  "EmailNotifier",
  inherit = Notifier,
  public = list(
    #' @field channel Always "email".
    channel = "email"
  ),
  private = list(
    # Concrete product formatting.
    format_message = function(to, message) sprintf("[EMAIL] to=%s: %s", to, message)
  )
)

#' SMS notifier. SMS bodies are limited to 160 characters, so longer text is
#' truncated with "..." to show that each product may apply its own rules.
SmsNotifier <- R6::R6Class(
  "SmsNotifier",
  inherit = Notifier,
  public = list(
    #' @field channel Always "sms".
    channel = "sms"
  ),
  private = list(
    # Concrete product formatting, with SMS length limit.
    format_message = function(to, message) {
      if (nchar(message) > 160) message <- paste0(substr(message, 1, 157), "...")
      sprintf("[SMS] to=%s: %s", to, message)
    }
  )
)

#' Push notifier (mobile push to a device token).
PushNotifier <- R6::R6Class(
  "PushNotifier",
  inherit = Notifier,
  public = list(
    #' @field channel Always "push".
    channel = "push"
  ),
  private = list(
    # Concrete product formatting.
    format_message = function(to, message) sprintf("[PUSH] to=%s: %s", to, message)
  )
)

#' Factory that creates notifiers by channel name.
#'
#' The registry maps a channel name to a zero-argument constructor. Built-in
#' channels are registered in `initialize()`; extra channels can be added with
#' `register()` (Open/Closed principle: extend without modifying).
NotificationFactory <- R6::R6Class(
  "NotificationFactory",
  public = list(
    #' @description Create a factory with email, sms and push registered.
    initialize = function() {
      private$registry <- list(
        email = function() EmailNotifier$new(),
        sms = function() SmsNotifier$new(),
        push = function() PushNotifier$new()
      )
    },

    #' @description Build a notifier for a channel (the factory method).
    #' @param channel Channel name; matching is case-insensitive.
    #' @return A Notifier subclass instance.
    create = function(channel) {
      key <- tolower(channel)
      constructor <- private$registry[[key]]
      if (is.null(constructor)) {
        stop(errorCondition(
          sprintf("unknown channel '%s' (known: %s)", channel, paste(self$channels(), collapse = ", ")),
          class = "unknown_channel_error", channel = channel
        ))
      }
      constructor()
    },

    #' @description Register (or replace) a channel.
    #' @param channel Channel name.
    #' @param constructor Zero-argument function returning a Notifier.
    #' @return The factory, invisibly.
    register = function(channel, constructor) {
      if (!is.function(constructor)) stop("constructor must be a function")
      private$registry[[tolower(channel)]] <- constructor
      invisible(self)
    },

    #' @description Known channel names, sorted.
    #' @return Character vector.
    # radix = byte order, independent of the locale, like every other language.
    channels = function() sort(names(private$registry), method = "radix")
  ),
  private = list(registry = NULL)
)

# ---- Demo: run this file as a script ---------------------------------------

#' Demo of the Factory Method lesson: runs only when this file is executed.
#'
#' Asks NotificationFactory for notifiers by channel name, sends through each,
#' registers a new channel at run time and shows the unknown-channel error.
#'
#' Run it from designpatterns/r (any working directory works):
#'   Rscript creational/factorymethod/factorymethod.R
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

  cat("== Factory Method ==\n")
  factory <- NotificationFactory$new()
  show("factory$channels()", factory$channels())
  for (ch in c("email", "sms", "push")) {
    n <- factory$create(ch)
    show(sprintf("create('%s')$send(...)", ch), n$send("alice", "Your order shipped"))
  }
  # Matching is case-insensitive; the caller never names a concrete class.
  show("class(create('EMAIL'))[1]", class(factory$create("EMAIL"))[1])
  # Edge case: SMS truncates bodies over 160 characters.
  long <- strrep("a", 200)
  sms <- factory$create("sms")$send("bob", long)
  show("sms send of a 200-char body: length / ending", c(nchar(sms), substring(sms, nchar(sms) - 4)))
  # Open/Closed: a new channel is a registration, not an edit to create().
  SlackNotifier <- R6::R6Class("SlackNotifier", inherit = Notifier,
    public = list(channel = "slack"),
    private = list(format_message = function(to, message) sprintf("[SLACK] to=%s: %s", to, message)))
  factory$register("slack", function() SlackNotifier$new())
  show("register('slack'); create('slack')$send(...)", factory$create("slack")$send("#ops", "deploy done"))
  show("create('fax')", attempt(factory$create("fax")))
  show("create('email')$send('', 'hi')", attempt(factory$create("email")$send("", "hi")))
})
