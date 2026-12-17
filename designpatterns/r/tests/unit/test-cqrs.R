# Unit tests: CQRS.
#
# Author: Animesh Kumar Dubey

new_catalog <- function() {
  write <- CatalogWriteModel$new()
  view <- ProductListView$new()
  list(write = write, view = view, projector = CatalogProjector$new(write, view))
}

test_that("commands record events with increasing positions", {
  c <- new_catalog()
  c$write$create_product("p1", "Mug", "kitchen", 1200)
  c$write$change_price("p1", 999)
  c$write$adjust_stock("p1", 3)
  events <- c$write$events_after(0)
  expect_equal(vapply(events, function(e) e$type, ""), c("ProductCreated", "PriceChanged", "StockAdjusted"))
  expect_equal(vapply(events, function(e) e$position, 0L), 1:3)
  expect_equal(events[[3]]$quantity, 3)
  expect_length(c$write$events_after(2), 1)
  expect_length(c$write$events_after(3), 0)
})

test_that("the read side is stale until projected", {
  c <- new_catalog()
  c$write$create_product("p1", "Mug", "kitchen", 1200)
  expect_length(c$view$list_category("kitchen"), 0)
  expect_equal(c$projector$lag(), 1)
  expect_equal(c$projector$project(), 1)
  expect_equal(c$view$list_category("kitchen"),
               list(list(sku = "p1", name = "Mug", price_cents = 1200, in_stock = FALSE)))
  expect_equal(c$projector$lag(), 0)
})

test_that("stock and price changes reach the view", {
  c <- new_catalog()
  c$write$create_product("p1", "Mug", "kitchen", 1200)
  c$write$adjust_stock("p1", 2)
  c$write$change_price("p1", 1100)
  c$projector$project()
  row <- c$view$list_category("kitchen")[[1]]
  expect_true(row$in_stock)
  expect_equal(row$price_cents, 1100)
  c$write$adjust_stock("p1", -2)
  c$projector$project()
  expect_false(c$view$list_category("kitchen")[[1]]$in_stock)
})

test_that("rows and categories are sorted", {
  c <- new_catalog()
  c$write$create_product("b2", "Bowl", "kitchen", 800)
  c$write$create_product("l1", "Lamp", "living", 4000)
  c$write$create_product("a1", "Cup", "kitchen", 500)
  c$projector$project()
  expect_equal(vapply(c$view$list_category("kitchen"), function(r) r$sku, ""), c("a1", "b2"))
  expect_equal(c$view$categories(), c("kitchen", "living"))
  expect_equal(c$view$list_category("garden"), list())
})

test_that("invalid commands are rejected and record nothing", {
  c <- new_catalog()
  expect_error(c$write$create_product("", "Mug", "k", 1), class = "command_rejected_error")
  expect_error(c$write$create_product("p1", "", "k", 1), class = "command_rejected_error")
  expect_error(c$write$create_product("p1", "Mug", "", 1), class = "command_rejected_error")
  expect_error(c$write$create_product("p1", "Mug", "k", 0), class = "command_rejected_error")
  c$write$create_product("p1", "Mug", "k", 1)
  expect_error(c$write$create_product("p1", "Mug", "k", 1), class = "command_rejected_error")
  expect_error(c$write$change_price("p9", 1), class = "command_rejected_error")
  expect_error(c$write$change_price("p1", -1), class = "command_rejected_error")
  expect_error(c$write$adjust_stock("p9", 1), class = "command_rejected_error")
  expect_error(c$write$adjust_stock("p1", 0), class = "command_rejected_error")
  expect_error(c$write$adjust_stock("p1", -1), class = "command_rejected_error")
  expect_equal(c$write$last_position(), 1)
})

test_that("setting the same price is accepted and recorded", {
  c <- new_catalog()
  c$write$create_product("p1", "Mug", "k", 100)
  c$write$change_price("p1", 100)
  expect_equal(c$write$last_position(), 2)
})
