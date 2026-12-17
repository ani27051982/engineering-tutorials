# Integration: API gateway -> mobile BFF -> service discovery + API
# composition -> pub/sub.
#
# The mobile BFF answers GET /mobile/orders/{id} for the user in x-user-id.
# Each downstream call first asks a DiscoveryClient for an instance (round
# robin), the OrderDetailsComposer joins the three answers, and
# "order.viewed" is published to a PubSubBroker, where an analytics
# subscription on "order.*" polls and acknowledges it. In-process only: base
# R has no HTTP server to test against.
#
# Author: Animesh Kumar Dubey

#' Wire the whole stack on one fake clock.
#' @return list(gw, clock, registry, broker, calls)
build_mobile_stack <- function() {
  clock <- new.env()
  clock$now <- 0
  now <- function() clock$now
  registry <- ServiceRegistry$new(10000, clock = now)
  registry$register("users", "users-a", "10.0.1.1:80")
  registry$register("users", "users-b", "10.0.1.2:80")
  registry$register("orders", "orders-a", "10.0.2.1:80")
  registry$register("recommendations", "recs-a", "10.0.3.1:80")
  discovery <- DiscoveryClient$new(registry)
  broker <- PubSubBroker$new(5000, clock = now)
  broker$subscribe("analytics", "order.*")

  # Stands in for the network: address -> calls received.
  calls <- new.env()
  hit <- function(service) {
    address <- discovery$next_instance(service)$address # errors if none is healthy
    calls[[address]] <- (if (is.null(calls[[address]])) 0 else calls[[address]]) + 1
  }
  composer <- OrderDetailsComposer$new(
    users = list(get_user = function(id) { hit("users"); list(id = id, name = "Ada") }),
    orders = list(get_order = function(id) {
      hit("orders")
      if (id != "o-1") stop("no order ", id)
      list(id = "o-1", user_id = "u-1",
           items = list(list(sku = "book", quantity = 2L, unit_price_cents = 1500L),
                        list(sku = "pen", quantity = 1L, unit_price_cents = 250L)))
    }),
    recommendations = list(recommend = function(id) { hit("recommendations"); c("lamp", "desk") })
  )
  mobile <- MobileBff$new(CatalogService$new(list(list(
    id = "p1", name = "Trail Shoe", description = "Light", price_cents = 8999L,
    image_url = "https://img/p1.jpg", category = "shoes", stock = 3L, weight_grams = 640L
  ))))

  mobile_bff <- function(request) {
    parts <- strsplit(sub("^/", "", request$path), "/", fixed = TRUE)[[1]] # mobile, orders, <id>
    if (identical(parts, c("mobile", "products"))) {
      cards <- mobile$product_list(1)$items
      return(http_response(200L, paste0(vapply(cards, function(card) paste0(card$id, ":", card$thumbnail_url),
                                                 character(1)), collapse = "")))
    }
    user_id <- request$headers[["x-user-id"]]
    d <- tryCatch(composer$get_order_details(user_id, parts[[3]]), composition_error = function(e) e)
    if (inherits(d, "composition_error")) {
      # A required downstream failed: the BFF answers 502 itself.
      return(http_response(502L, paste("cannot build order details:", d$part)))
    }
    broker$publish("order.viewed", paste0(d$order_id, ":", user_id))
    recs <- if (is.null(d$recommendations)) "-" else paste(d$recommendations, collapse = ",")
    http_response(200L, sprintf("order=%s user=%s total_cents=%s items=%s recommendations=%s errors=%s",
                                d$order_id, d$user_name, format(d$total_cents), format(d$item_count),
                                recs, paste(d$errors, collapse = ",")))
  }
  gw <- ApiGateway$new()
  gw$add_route("/mobile", "mobile-bff")
  gw$register_service("mobile-bff", mobile_bff)
  list(gw = gw, clock = clock, registry = registry, broker = broker, calls = calls)
}

get_mobile <- function(s, path) s$gw$handle(list(method = "GET", path = path, headers = list(`x-user-id` = "u-1")))

FULL_BODY <- "order=o-1 user=Ada total_cents=3250 items=3 recommendations=lamp,desk errors="

test_that("composed order details come back through the gateway", {
  s <- build_mobile_stack()
  r <- get_mobile(s, "/mobile/orders/o-1")
  expect_equal(r$status, 200L)
  expect_equal(r$body, FULL_BODY)
  expect_equal(r$headers[["x-request-id"]], "req-1")
})

test_that("discovery spreads user calls over both instances", {
  s <- build_mobile_stack()
  get_mobile(s, "/mobile/orders/o-1")
  get_mobile(s, "/mobile/orders/o-1")
  expect_equal(s$calls[["10.0.1.1:80"]], 1)
  expect_equal(s$calls[["10.0.1.2:80"]], 1)
  expect_equal(s$calls[["10.0.2.1:80"]], 2)
})

test_that("the order.viewed event reaches analytics once and is acknowledged", {
  s <- build_mobile_stack()
  get_mobile(s, "/mobile/orders/o-1")
  messages <- s$broker$poll("analytics", 10)
  expect_length(messages, 1)
  expect_equal(messages[[1]]$topic, "order.viewed")
  expect_equal(messages[[1]]$payload, "o-1:u-1")
  expect_true(s$broker$ack("analytics", messages[[1]]$id))
  expect_equal(s$broker$pending_count("analytics"), 0)
})

test_that("an expired recommendations instance gives a partial response", {
  s <- build_mobile_stack()
  s$clock$now <- 6000
  s$registry$heartbeat("users", "users-a")
  s$registry$heartbeat("users", "users-b")
  s$registry$heartbeat("orders", "orders-a")
  s$clock$now <- 10000 # recs-a missed its heartbeat and expired
  r <- get_mobile(s, "/mobile/orders/o-1")
  expect_equal(r$status, 200L)
  expect_true(endsWith(r$body, "recommendations=- errors=recommendations"), info = r$body)
})

test_that("a missing order is a bad gateway and publishes nothing", {
  s <- build_mobile_stack()
  r <- get_mobile(s, "/mobile/orders/o-404")
  expect_equal(r$status, 502L)
  expect_equal(r$body, "cannot build order details: order")
  expect_equal(s$broker$pending_count("analytics"), 0)
})

test_that("the mobile product list is served by the same BFF", {
  s <- build_mobile_stack()
  expect_equal(get_mobile(s, "/mobile/products")$body, "p1:https://img/p1.jpg?w=200")
})
