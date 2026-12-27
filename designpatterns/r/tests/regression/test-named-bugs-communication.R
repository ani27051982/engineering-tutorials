# Named regression tests for the microservices communication lessons. Each
# test name says which bug it guards against.
#
# Author: Animesh Kumar Dubey

test_that("bug: round robin index must stay in range after an instance expires", {
  now <- 0
  registry <- ServiceRegistry$new(1000, clock = function() now)
  for (id in c("a", "b", "c")) registry$register("orders", id, paste0("addr-", id))
  client <- DiscoveryClient$new(registry)
  client$next_instance("orders")
  client$next_instance("orders") # counter 2: would pick "c" next
  now <- 600
  registry$heartbeat("orders", "a")
  now <- 1000 # b and c expire
  for (i in 1:3) expect_equal(client$next_instance("orders")$address, "addr-a")
})

test_that("bug: a late heartbeat must not revive an expired instance", {
  now <- 0
  registry <- ServiceRegistry$new(1000, clock = function() now)
  registry$register("users", "u-1", "10.0.0.1:80")
  now <- 1000
  expect_error(registry$heartbeat("users", "u-1"), class = "unknown_instance_error")
  expect_error(registry$healthy_instances("users"), class = "unknown_service_error")
})

test_that("bug: the composer must call later parts after an earlier part fails", {
  called <- character(0)
  composer <- ApiComposer$new()
  composer$add_part("user", TRUE, function() { called <<- c(called, "user"); stop("down") })
  composer$add_part("order", TRUE, function() { called <<- c(called, "order"); "o" })
  composer$add_part("recommendations", FALSE, function() { called <<- c(called, "recommendations"); stop("down") })
  err <- tryCatch(composer$compose(), composition_error = function(e) e)
  expect_equal(err$part, "user")
  expect_equal(called, c("user", "order", "recommendations"))
})

test_that("bug: mobile next_page must be NULL when the last page is exactly full", {
  products <- lapply(1:4, function(i) list(id = paste0("p", i), name = "n", description = "", price_cents = 1L,
                                           image_url = "i", category = "c", stock = 1L, weight_grams = 1L))
  page <- MobileBff$new(CatalogService$new(products), 2L)$product_list(2)
  expect_length(page$items, 2)
  expect_null(page$next_page)
})

test_that("bug: an ack in one subscription must not remove the other copy", {
  broker <- PubSubBroker$new(1000)
  broker$subscribe("billing", "orders.created")
  broker$subscribe("email", "orders.created")
  id <- broker$publish("orders.created", "o-1")
  broker$poll("billing", 1)
  expect_true(broker$ack("billing", id))
  got <- broker$poll("email", 1)
  expect_length(got, 1)
  expect_equal(got[[1]]$id, id)
})

test_that("bug: a wildcard must not match extra segments", {
  expect_false(topic_matches("orders.*", "orders.created.eu"))
  expect_false(topic_matches("orders.*", "orders"))
  expect_true(topic_matches("orders.*", "orders.created"))
})

test_that("bug: a negative related limit was accepted and dropped related products from the end", {
  expect_error(WebBff$new(CatalogService$new(list()), related_limit = -1), class = "invalid_argument_error")
})
