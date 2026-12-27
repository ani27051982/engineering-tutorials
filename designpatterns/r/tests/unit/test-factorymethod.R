# Unit tests: Factory Method (NotificationFactory).
#
# Author: Animesh Kumar Dubey

test_that("factory creates the right notifier per channel", {
  f <- NotificationFactory$new()
  expect_s3_class(f$create("email"), "EmailNotifier")
  expect_s3_class(f$create("sms"), "SmsNotifier")
  expect_s3_class(f$create("push"), "PushNotifier")
  expect_s3_class(f$create("EMAIL"), "Notifier") # case-insensitive
})

test_that("each notifier formats its message", {
  f <- NotificationFactory$new()
  expect_equal(f$create("email")$send("alice@example.com", "Hi"), "[EMAIL] to=alice@example.com: Hi")
  expect_equal(f$create("sms")$send("+15550100", "Code 1234"), "[SMS] to=+15550100: Code 1234")
  expect_equal(f$create("push")$send("device-9", "Ping"), "[PUSH] to=device-9: Ping")
})

test_that("unknown channel is an error naming the channel", {
  f <- NotificationFactory$new()
  expect_error(f$create("fax"), class = "unknown_channel_error")
  expect_error(f$create("fax"), "fax")
})

test_that("sms truncates long bodies to 160 characters", {
  out <- NotificationFactory$new()$create("sms")$send("+1", strrep("a", 200))
  body <- sub("^\\[SMS\\] to=\\+1: ", "", out)
  expect_equal(nchar(body), 160)
  expect_true(endsWith(body, "..."))
})

test_that("empty recipient is rejected for every channel", {
  f <- NotificationFactory$new()
  for (ch in f$channels()) expect_error(f$create(ch)$send("", "x"), class = "invalid_recipient_error")
})

test_that("new channels can be registered without editing the factory", {
  Slack <- R6::R6Class("SlackNotifier", inherit = Notifier, public = list(channel = "slack"),
                       private = list(format_message = function(to, message) paste0("[SLACK] #", to, ": ", message)))
  f <- NotificationFactory$new()$register("slack", function() Slack$new())
  expect_equal(f$channels(), c("email", "push", "slack", "sms"))
  expect_equal(f$create("slack")$send("ops", "deployed"), "[SLACK] #ops: deployed")
})

test_that("NA is not a recipient or a message", {
  email <- NotificationFactory$new()$create("email")
  expect_error(email$send(NA_character_, "hi"), class = "invalid_recipient_error")
  expect_error(email$send("bob", NA_character_), "message must be a single string")
})
