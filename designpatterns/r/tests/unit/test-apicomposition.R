# Unit tests: API Composition (required and optional parts, partial responses).
#
# Author: Animesh Kumar Dubey

ada <- list(get_user = function(user_id) list(id = user_id, name = "Ada"))
order_o1 <- list(get_order = function(order_id) list(
  id = order_id, user_id = "u-1",
  items = list(list(sku = "book", quantity = 2L, unit_price_cents = 1500L),
               list(sku = "pen", quantity = 1L, unit_price_cents = 250L))
))
recs_of <- function(value) list(recommend = function(user_id) value)
down <- function(name) setNames(list(function(id) stop(paste(name, "down"))), name)

test_that("all parts answer", {
  d <- OrderDetailsComposer$new(ada, order_o1, recs_of(c("lamp", "desk")))$get_order_details("u-1", "o-1")
  expect_equal(d$user_name, "Ada")
  expect_equal(d$total_cents, 3250)
  expect_equal(d$item_count, 3)
  expect_equal(d$recommendations, c("lamp", "desk"))
  expect_equal(d$errors, character(0))
})

test_that("a failed optional part gives a partial response", {
  d <- OrderDetailsComposer$new(ada, order_o1, down("recommend"))$get_order_details("u-1", "o-1")
  expect_null(d$recommendations)
  expect_true("recommendations" %in% names(d)) # present, and NULL
  expect_equal(d$errors, "recommendations")
})

test_that("empty recommendations are a success, not an error", {
  d <- OrderDetailsComposer$new(ada, order_o1, recs_of(character(0)))$get_order_details("u-1", "o-1")
  expect_equal(d$recommendations, character(0))
  expect_equal(d$errors, character(0))
})

test_that("a failed required part fails the whole request", {
  err <- tryCatch(OrderDetailsComposer$new(ada, down("get_order"), recs_of("x"))$get_order_details("u-1", "o-1"),
                  composition_error = function(e) e)
  expect_s3_class(err, "composition_error")
  expect_equal(err$part, "order")
})

test_that("the first failed required part in part order is reported", {
  err <- tryCatch(
    OrderDetailsComposer$new(down("get_user"), down("get_order"), down("recommend"))$get_order_details("u", "o"),
    composition_error = function(e) e
  )
  expect_equal(err$part, "user")
})

test_that("every part is called once even after a failure", {
  called <- character(0)
  composer <- ApiComposer$new()
  composer$add_part("a", TRUE, function() { called <<- c(called, "a"); stop("x") })
  composer$add_part("b", FALSE, function() { called <<- c(called, "b"); 1 })
  expect_error(composer$compose(), class = "composition_error")
  expect_equal(called, c("a", "b"))
})

test_that("compose returns values and failed optional parts with messages", {
  composer <- ApiComposer$new()
  composer$add_part("a", TRUE, function() 1)
  composer$add_part("b", FALSE, function() stop("timeout"))
  result <- composer$compose()
  expect_equal(result$values, list(a = 1))
  expect_equal(result$errors, list(list(part = "b", message = "timeout")))
})

test_that("a duplicate part name is an error", {
  composer <- ApiComposer$new()
  composer$add_part("a", TRUE, function() 1)
  expect_error(composer$add_part("a", FALSE, function() 2), class = "duplicate_part_error")
})

test_that("a NULL answer from a part is a success, not a missing part", {
  d <- OrderDetailsComposer$new(ada, order_o1, recs_of(NULL))$get_order_details("u-1", "o-1")
  expect_equal(d$recommendations, character(0))
  expect_equal(d$errors, character(0))
})
