# Feature Flags pattern: decide per user, at run time, whether a feature is on.
#
# Shipping code and releasing a feature become two separate steps: the code
# goes out dark, and a flag turns it on for testers, for a country, for a
# percentage of users or for everybody, and off again (the kill switch)
# without a deploy. Rules are checked in a fixed order, first match wins:
#
#   1. unknown flag      -> the caller's default   reason "unknown_flag"
#   2. enabled is FALSE  -> FALSE                   reason "kill_switch"
#   3. user on allowlist -> TRUE                    reason "allowlist"
#   4. user on denylist  -> FALSE                   reason "denylist"
#   5. first attribute rule that matches -> its value, reason "rule"
#   6. stable_bucket("<flag>:<user>") < rollout_percent -> TRUE, "rollout"
#   7. otherwise the flag's default_value           reason "default"
#
# An anonymous user (user_id "") never matches a list and is never in a
# rollout. stable_bucket() comes from microservices/canary/canary.R (loaded
# before this file), so flags and canaries always agree on a user's bucket.
#
# Author: Animesh Kumar Dubey

#' Why an evaluation returned its value (values match the fixtures).
Reason <- list(KILL_SWITCH = "kill_switch", ALLOWLIST = "allowlist", DENYLIST = "denylist",
               RULE = "rule", ROLLOUT = "rollout", DEFAULT = "default", UNKNOWN_FLAG = "unknown_flag")

#' Signal a flag_error (an invalid definition or an unknown flag).
#' @param ... Message parts, pasted together.
flag_error <- function(...) {
  stop(errorCondition(paste0(...), class = "flag_error"))
}

#' Serve `value` when the context attribute `attribute` equals `equals`
#' exactly (case-sensitive).
#'
#' @param attribute Attribute name, e.g. "country".
#' @param equals Required value.
#' @param value Logical served on a match.
#' @return A list of class `attribute_rule`.
AttributeRule <- function(attribute, equals, value) {
  structure(list(attribute = attribute, equals = equals, value = isTRUE(value)), class = "attribute_rule")
}

#' Everything that decides one flag; `enabled = FALSE` is the kill switch.
#'
#' @param name Flag name (non-empty).
#' @param enabled FALSE turns the flag off for everybody.
#' @param default_value Value when no rule matches.
#' @param allowlist,denylist User ids (character vectors or lists of strings).
#' @param rules List of AttributeRule(), checked in order.
#' @param rollout_percent 0..100.
#' @return A list of class `flag_definition`.
FlagDefinition <- function(name, enabled = TRUE, default_value = FALSE, allowlist = character(),
                           denylist = character(), rules = list(), rollout_percent = 0L) {
  structure(list(name = name, enabled = isTRUE(enabled), default_value = isTRUE(default_value),
                 allowlist = as.character(unlist(allowlist)), denylist = as.character(unlist(denylist)),
                 rules = rules, rollout_percent = rollout_percent),
            class = "flag_definition")
}

#' Who is asking.
#'
#' @param user_id User id; "" is anonymous.
#' @param attributes Named list of strings, e.g. list(country = "DE").
#' @return A list of class `evaluation_context`.
EvaluationContext <- function(user_id = "", attributes = list()) {
  structure(list(user_id = user_id, attributes = attributes), class = "evaluation_context")
}

#' The decided value and the rule that decided it.
#' @param value Logical.
#' @param reason One of the Reason strings.
#' @return list(value, reason).
Evaluation <- function(value, reason) list(value = value, reason = reason)

#' An in-memory flag store.
#'
#' @examples
#' flags <- FeatureFlags$new()
#' flags$define(FlagDefinition("new-checkout", allowlist = "qa-1"))
#' flags$evaluate("new-checkout", EvaluationContext("qa-1"), FALSE)$reason # "allowlist"
FeatureFlags <- R6::R6Class(
  "FeatureFlags",
  public = list(
    #' @description Start with no flags.
    initialize = function() private$flags <- list(),

    #' @description Add a flag. Errors (class `flag_error`) for an empty or
    #'   duplicate name or a rollout outside 0..100.
    #' @param definition A FlagDefinition().
    #' @return The store, invisibly.
    define = function(definition) {
      if (!inherits(definition, "flag_definition")) stop("definition must come from FlagDefinition()")
      name <- definition$name
      if (!is.character(name) || length(name) != 1 || !nzchar(name)) flag_error("flag name must not be empty")
      if (name %in% names(private$flags)) flag_error("flag '", name, "' already exists")
      check_percent(definition$rollout_percent)
      private$flags[[name]] <- definition
      invisible(self)
    },

    #' @description Turn the flag off for everybody, whatever the other rules say.
    #' @param name Flag name; errors if unknown.
    #' @return The store, invisibly.
    kill = function(name) private$set(name, "enabled", FALSE),

    #' @description Undo kill().
    #' @param name Flag name; errors if unknown.
    #' @return The store, invisibly.
    enable = function(name) private$set(name, "enabled", TRUE),

    #' @description Change the rollout percentage.
    #' @param name Flag name; errors if unknown.
    #' @param percent 0..100; errors otherwise.
    #' @return The store, invisibly.
    set_rollout = function(name, percent) {
      private$get(name)
      check_percent(percent)
      private$set(name, "rollout_percent", percent)
    },

    #' @description Decide `name` for `context`. Never fails: an unknown flag
    #'   gives `default` with reason "unknown_flag".
    #' @param name Flag name.
    #' @param context An EvaluationContext().
    #' @param default The caller's fallback value.
    #' @return Evaluation(value, reason).
    evaluate = function(name, context, default) {
      if (!(name %in% names(private$flags))) {
        # Code may ship before its flag is created (or after it is deleted):
        # the caller's default keeps it working.
        return(Evaluation(default, Reason$UNKNOWN_FLAG))
      }
      flag <- private$flags[[name]]
      if (!flag$enabled) return(Evaluation(FALSE, Reason$KILL_SWITCH))
      user <- context$user_id
      # An anonymous user has no identity to list or to bucket.
      known <- nzchar(user)
      if (known && user %in% flag$allowlist) return(Evaluation(TRUE, Reason$ALLOWLIST))
      if (known && user %in% flag$denylist) return(Evaluation(FALSE, Reason$DENYLIST))
      attrs <- context$attributes
      for (rule in flag$rules) {
        # %in% names() first: a missing attribute must not match anything.
        if (rule$attribute %in% names(attrs) && identical(attrs[[rule$attribute]], rule$equals)) {
          return(Evaluation(rule$value, Reason$RULE))
        }
      }
      if (known && stable_bucket(paste0(flag$name, ":", user)) < flag$rollout_percent) {
        return(Evaluation(TRUE, Reason$ROLLOUT))
      }
      Evaluation(flag$default_value, Reason$DEFAULT)
    },

    #' @description Just the value of evaluate().
    #' @param name Flag name.
    #' @param context An EvaluationContext().
    #' @param default The caller's fallback value.
    #' @return Logical.
    is_enabled = function(name, context, default = FALSE) self$evaluate(name, context, default)$value
  ),
  private = list(
    flags = NULL,

    get = function(name) {
      if (!(is.character(name) && length(name) == 1 && name %in% names(private$flags))) {
        flag_error("unknown flag '", name, "'")
      }
      private$flags[[name]]
    },

    set = function(name, field, value) {
      flag <- private$get(name)
      flag[[field]] <- value
      private$flags[[name]] <- flag
      invisible(self)
    }
  )
)

#' Signal a flag_error unless `percent` is a number in 0..100.
#' @param percent Rollout percentage.
check_percent <- function(percent) {
  if (!(is.numeric(percent) && length(percent) == 1 && !is.na(percent) && percent >= 0 && percent <= 100)) {
    flag_error("rollout percent must be in 0..100, got ", format(percent))
  }
}

# ---- Demo: run this file as a script ---------------------------------------

#' Demo of the Feature Flags lesson: runs only when this file is executed.
#'
#' Evaluates flags in their fixed rule order (kill switch, allowlist,
#' denylist, attribute rules, percentage rollout, default) and prints the reason.
#'
#' Run it from designpatterns/r (any working directory works):
#'   Rscript microservices/featureflags/featureflags.R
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

  cat("== Feature Flags ==\n")
  flags <- FeatureFlags$new()
  flags$define(FlagDefinition("new-checkout", allowlist = "alice", denylist = "mallory",
    rules = list(AttributeRule("plan", "beta", TRUE)), rollout_percent = 20))
  check <- function(user, attrs = list()) {
    e <- flags$evaluate("new-checkout", EvaluationContext(user, attrs), default = FALSE)
    sprintf("%s (%s)", e$value, e$reason)
  }
  show("alice (allowlisted)", check("alice"))
  show("mallory with plan=beta (denylist beats rules)", check("mallory", list(plan = "beta")))
  show("bob with plan=beta", check("bob", list(plan = "beta")))
  # Rollout uses a stable bucket of "flag:user", so each user keeps their answer.
  rolled <- vapply(sprintf("user-%d", 1:100), function(u) flags$is_enabled("new-checkout", EvaluationContext(u)), TRUE)
  show("users 1..100 at 20% rollout, enabled count", sum(rolled))
  flags$set_rollout("new-checkout", 100)
  show("set_rollout(100); carol", check("carol"))
  show("anonymous user (no id, no rollout)", check(""))
  # The kill switch wins over everything, even the allowlist.
  flags$kill("new-checkout")
  show("kill(); alice", check("alice"))
  flags$enable("new-checkout")
  show("enable(); alice", check("alice"))
  e <- flags$evaluate("dark-mode", EvaluationContext("alice"), default = TRUE)
  show("unknown flag 'dark-mode' with default TRUE", sprintf("%s (%s)", e$value, e$reason))
  show("set_rollout('new-checkout', 150)", attempt(flags$set_rollout("new-checkout", 150)))
  show("define the same flag twice", attempt(flags$define(FlagDefinition("new-checkout"))))
})
