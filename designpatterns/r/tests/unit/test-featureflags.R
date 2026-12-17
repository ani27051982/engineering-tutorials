# Unit tests: FeatureFlags (rule order, kill switch, rollout, validation).
#
# Author: Animesh Kumar Dubey

ctx <- function(user = "", ...) EvaluationContext(user, list(...))

new_flags <- function(...) {
  flags <- FeatureFlags$new()
  flags$define(FlagDefinition("f", ...))
  flags
}

test_that("an unknown flag returns the caller's default", {
  flags <- FeatureFlags$new()
  expect_equal(flags$evaluate("nope", ctx("u"), TRUE), list(value = TRUE, reason = "unknown_flag"))
  expect_false(flags$is_enabled("nope", ctx("u")))
})

test_that("the kill switch beats every other rule", {
  flags <- new_flags(allowlist = "u", rollout_percent = 100)
  flags$kill("f")
  expect_equal(flags$evaluate("f", ctx("u"), TRUE), list(value = FALSE, reason = "kill_switch"))
  flags$enable("f")
  expect_equal(flags$evaluate("f", ctx("u"), TRUE)$reason, "allowlist")
})

test_that("the allowlist is checked before the denylist", {
  flags <- new_flags(allowlist = c("both", "qa"), denylist = c("both", "vip"))
  expect_equal(flags$evaluate("f", ctx("both"), FALSE)$reason, "allowlist")
  expect_equal(flags$evaluate("f", ctx("vip"), TRUE), list(value = FALSE, reason = "denylist"))
})

test_that("the first matching attribute rule wins, case-sensitively", {
  flags <- new_flags(rules = list(AttributeRule("country", "DE", TRUE), AttributeRule("plan", "free", FALSE)))
  expect_equal(flags$evaluate("f", ctx("u", country = "DE", plan = "free"), FALSE),
               list(value = TRUE, reason = "rule"))
  expect_equal(flags$evaluate("f", ctx("u", plan = "free"), TRUE), list(value = FALSE, reason = "rule"))
  expect_equal(flags$evaluate("f", ctx("u", country = "de"), FALSE)$reason, "default")
})

test_that("rollout uses the bucket of 'flag:user'", {
  flags <- new_flags()
  users <- sprintf("user-%d", 1:50)
  flags$set_rollout("f", 30)
  on <- vapply(users, function(u) flags$is_enabled("f", ctx(u)), TRUE)
  expected <- vapply(users, function(u) stable_bucket(paste0("f:", u)) < 30, TRUE)
  expect_equal(on, expected)
  flags$set_rollout("f", 100)
  expect_true(all(vapply(users, function(u) flags$is_enabled("f", ctx(u)), TRUE)))
})

test_that("otherwise the flag's own default applies", {
  flags <- new_flags(default_value = TRUE)
  expect_equal(flags$evaluate("f", ctx("u"), FALSE), list(value = TRUE, reason = "default"))
})

test_that("definitions and changes are validated", {
  flags <- new_flags()
  expect_error(flags$define(FlagDefinition("f")), class = "flag_error")
  expect_error(flags$define(FlagDefinition("")), class = "flag_error")
  expect_error(flags$define(FlagDefinition("g", rollout_percent = 101)), class = "flag_error")
  expect_error(flags$set_rollout("f", -1), class = "flag_error")
  expect_error(flags$kill("missing"), class = "flag_error")
  expect_error(flags$set_rollout("missing", 10), class = "flag_error")
})
