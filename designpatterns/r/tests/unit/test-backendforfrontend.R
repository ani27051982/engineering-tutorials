# Unit tests: Backend for Frontend (one catalog, a mobile and a web BFF).
#
# Author: Animesh Kumar Dubey

product <- function(id, category, stock) {
  list(id = id, name = paste0("name-", id), description = paste("about", id), price_cents = 1000L,
       image_url = sprintf("https://img/%s.jpg", id), category = category, stock = stock, weight_grams = 500L)
}
catalog <- function() {
  CatalogService$new(list(product("p1", "shoes", 3L), product("p2", "shoes", 0L), product("p3", "jackets", 1L),
                          product("p4", "shoes", 2L), product("p5", "socks", 9L)))
}

test_that("mobile pages are small, lean and carry thumbnails", {
  page <- MobileBff$new(catalog())$product_list(1)
  expect_length(page$items, 2)
  expect_equal(names(page$items[[1]]), c("id", "name", "price_cents", "thumbnail_url"))
  expect_equal(page$items[[1]]$thumbnail_url, "https://img/p1.jpg?w=200")
  expect_equal(page$next_page, 2L)
  expect_null(MobileBff$new(catalog())$product_list(3)$next_page)
})

test_that("a page past the end is empty, not an error", {
  page <- MobileBff$new(catalog())$product_list(9)
  expect_length(page$items, 0)
  expect_null(page$next_page)
  expect_length(WebBff$new(catalog())$product_list(3)$items, 0)
})

test_that("page zero is an error for both clients", {
  expect_error(MobileBff$new(catalog())$product_list(0), class = "invalid_page_error")
  expect_error(WebBff$new(catalog())$product_list(0), class = "invalid_page_error")
})

test_that("web pages carry totals and full details", {
  page <- WebBff$new(catalog())$product_list(2)
  expect_length(page$items, 1)
  expect_equal(page[c("page", "page_size", "total_items", "total_pages")],
               list(page = 2, page_size = 4L, total_items = 5L, total_pages = 2))
  expect_equal(page$items[[1]]$description, "about p5")
})

test_that("the mobile detail hides the stock count", {
  d <- MobileBff$new(catalog())$product_detail("p2")
  expect_false(d$in_stock)
  expect_null(d$stock)
  expect_null(d$weight_grams)
})

test_that("the web detail includes related items in catalog order", {
  d <- WebBff$new(catalog())$product_detail("p2")
  expect_equal(vapply(d$related, function(r) r$id, character(1)), c("p1", "p4"))
  expect_equal(d$image_url, "https://img/p2.jpg")
  expect_length(WebBff$new(catalog())$product_detail("p5")$related, 0)
  expect_length(WebBff$new(catalog(), related_limit = 1L)$product_detail("p1")$related, 1)
})

test_that("an unknown product is an error for both clients", {
  expect_error(MobileBff$new(catalog())$product_detail("x"), class = "unknown_product_error")
  expect_error(WebBff$new(catalog())$product_detail("x"), class = "unknown_product_error")
})

test_that("a page size below one is rejected", {
  expect_error(MobileBff$new(catalog(), 0), class = "invalid_argument_error")
  expect_error(WebBff$new(catalog(), 0), class = "invalid_argument_error")
})

test_that("one general product fits neither client", {
  general <- catalog()$get_product("p1")
  card <- MobileBff$new(catalog())$product_list(1)$items[[1]]
  # The phone would download twice the fields, internal ones included ...
  expect_equal(length(general), 8)
  expect_equal(length(card), 4)
  # ... while the web page would still need more calls for related items.
  expect_null(general$related)
  expect_length(WebBff$new(catalog())$product_detail("p1")$related, 2)
})
