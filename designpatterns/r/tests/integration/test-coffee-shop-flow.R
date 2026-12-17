# Integration 5: Factory + Decorator + Strategy + Builder + Singleton in one
# small "coffee shop" checkout flow:
#   1. decorate drinks from menu keys (Decorator),
#   2. price the order with a strategy chosen from config (Strategy, Singleton),
#   3. notify the customer on their channel (Factory Method),
#   4. build the webhook request for the receipt service (Builder).
#
# Author: Animesh Kumar Dubey

#' Run one checkout: decorate drinks, price, notify, build receipt request.
#' @return list(total, note, receipt)
checkout <- function(items, quantity, customer, channel) {
  cfg <- get_app_config()
  drinks <- lapply(items, function(it) order_coffee(it$base, it$addons))
  unit_cents <- sum(vapply(drinks, function(d) d$cost(), numeric(1)))
  strategy <- make_pricing_strategy(cfg$get("pricing", "regular"), cfg$get("pricing_params", list()))
  total <- price_line_item(strategy, unit_cents, quantity)
  note <- NotificationFactory$new()$create(channel)$send(customer, sprintf("Total %d cents", as.integer(total)))
  receipt <- HttpRequestBuilder$new()$method("POST")$url("https://receipts.example.com/v1/receipts")$
    header("Content-Type", "application/json")$
    body(jsonlite::toJSON(list(customer = customer, total_cents = total,
                               items = vapply(drinks, function(d) d$description(), "")), auto_unbox = TRUE))$
    build()
  list(total = total, note = note, receipt = receipt)
}

items <- list(list(base = "espresso", addons = c("milk")), list(base = "house_blend", addons = character()))

test_that("regular pricing end to end", {
  reset_app_config_for_tests()
  res <- checkout(items, 2, "alice@example.com", "email")
  expect_equal(res$total, 800) # (250 + 150) * 2
  expect_equal(res$note, "[EMAIL] to=alice@example.com: Total 800 cents")
  expect_equal(res$receipt$method, "POST")
  body <- jsonlite::fromJSON(res$receipt$body)
  expect_equal(body$items, c("Espresso, Milk", "House Blend"))
})

test_that("switching the strategy in config changes the total everywhere", {
  reset_app_config_for_tests()
  get_app_config()$set("pricing", "percentage")$set("pricing_params", list(percent = 10))
  res <- checkout(items, 2, "+15550100", "sms")
  expect_equal(res$total, 720)
  expect_equal(res$note, "[SMS] to=+15550100: Total 720 cents")
  reset_app_config_for_tests()
})

test_that("bulk pricing kicks in for large orders", {
  reset_app_config_for_tests()
  get_app_config()$set("pricing", "bulk")$set("pricing_params", list(threshold = 10, discount_cents = 50))
  expect_equal(checkout(items, 10, "dev-1", "push")$total, 3500) # (400 - 50) * 10
  reset_app_config_for_tests()
})

test_that("bad input from any pattern surfaces as its own error", {
  reset_app_config_for_tests()
  expect_error(checkout(list(list(base = "tea", addons = character())), 1, "a", "email"),
               class = "unknown_menu_item_error")
  expect_error(checkout(items, 1, "a", "pigeon"), class = "unknown_channel_error")
})
