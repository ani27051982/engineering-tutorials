# Integration: database per service -> event store -> queue with DLQ ->
# idempotent consumer -> CQRS view.
#
# The order service checks credit through the customer service's API and
# records each accepted order as an "OrderPlaced" event in an event-sourced
# store. A relay publishes the store's events to a work queue (at least once,
# so one event arrives twice). A retrying consumer with a dead letter queue
# hands each message to an idempotent billing consumer, whose handler also
# removes the item from the catalogue's write model. The catalogue's CQRS read
# model shows the stock change only after projection. An order for an unknown
# product is a poison message: it ends in the DLQ and is redriven once the
# product exists.
#
# Author: Animesh Kumar Dubey

# All the services of the flow, wired together in memory (an environment, so
# the helpers below can update it in place).
new_shop <- function() {
  shop <- new.env()
  shop$customers <- CustomerService$new()
  shop$customers$register_customer("c1", 10000)
  shop$customers$register_customer("c2", 3000)
  shop$orders <- OrderService$new(shop$customers)
  shop$events <- EventStore$new()

  shop$catalog <- CatalogWriteModel$new()
  shop$view <- ProductListView$new()
  shop$projector <- CatalogProjector$new(shop$catalog, shop$view)
  shop$catalog$create_product("sku-1", "Mug", "kitchen", 1200)
  shop$catalog$adjust_stock("sku-1", 2)
  shop$catalog$create_product("sku-2", "Lamp", "living", 4000)
  shop$catalog$adjust_stock("sku-2", 1)
  shop$projector$project()

  bill_and_pick <- function(message, tx) {
    parts <- strsplit(message$body, ":", fixed = TRUE)[[1]]
    tx$put(parts[[1]], tx$get(parts[[1]]) + as.numeric(parts[[2]]))
    # Last step of the handler: if the product is unknown this fails and the
    # billing write above is rolled back with it.
    shop$catalog$adjust_stock(parts[[3]], -1)
  }
  shop$billing <- IdempotentMessageConsumer$new(bill_and_pick, function() 0, 60000)
  shop$queue <- WorkQueue$new()
  shop$dlq <- DeadLetterQueue$new()
  shop$consumer <- RetryingConsumer$new(shop$queue, shop$dlq, function(m) {
    shop$billing$handle(Message(m$message_id, m$body))
  }, max_attempts = 2)
  shop$relayed <- 0
  shop
}

place <- function(shop, order_id, customer_id, amount_cents, sku) {
  shop$orders$place_order(order_id, customer_id, amount_cents)
  event <- list(type = "OrderPlaced", order_id = order_id, customer_id = customer_id,
                amount_cents = amount_cents, sku = sku)
  shop$events$append(paste0("order-", order_id), 0, list(event))
}

relay <- function(shop, duplicate_first = FALSE) {
  recorded <- shop$events$read_all(shop$relayed)
  for (i in seq_along(recorded)) {
    r <- recorded[[i]]
    body <- sprintf("%s:%s:%s", r$event$customer_id, r$event$amount_cents, r$event$sku)
    message_id <- sprintf("%s@%d", r$stream_id, r$version)
    shop$queue$publish(message_id, body)
    if (duplicate_first && i == 1) shop$queue$publish(message_id, body) # at-least-once redelivery
    shop$relayed <- r$position
  }
}

in_stock <- function(shop, category) vapply(shop$view$list_category(category), function(r) r$in_stock, TRUE)

test_that("orders flow through every data pattern", {
  shop <- new_shop()
  place(shop, "o1", "c1", 1200, "sku-1")
  # Refused by the customer service: no event is recorded.
  expect_error(place(shop, "o2", "c2", 4000, "sku-2"), class = "credit_limit_exceeded_error")
  place(shop, "o3", "c1", 4000, "sku-2")
  place(shop, "o4", "c1", 1200, "sku-404") # credit is fine, but the product does not exist
  expect_equal(shop$events$version("order-o2"), 0)
  expect_equal(shop$customers$available_credit("c1"), 3600)

  # A retried request cannot record the same order twice: the stream moved on.
  again <- shop$events$read_stream("order-o1")[[1]]$event
  expect_error(shop$events$append("order-o1", 0, list(again)), class = "concurrency_conflict_error")

  relay(shop, duplicate_first = TRUE)
  deliveries <- shop$consumer$drain()
  expect_equal(
    lapply(deliveries, function(d) list(d$message_id, d$outcome, d$attempt)),
    list(list("order-o1@1", "acked", 1L),
         list("order-o1@1", "acked", 1L), # the duplicate: acknowledged, but skipped by billing
         list("order-o3@1", "acked", 1L),
         list("order-o4@1", "retried", 1L),
         list("order-o4@1", "dead_lettered", 2L)))
  expect_equal(shop$billing$value("c1"), 5200)
  expect_equal(shop$billing$duplicates(), 1)
  dead <- shop$dlq$entries()
  expect_length(dead, 1)
  expect_equal(dead[[1]]$message_id, "order-o4@1")
  expect_equal(dead[[1]]$attempts, 2L)
  expect_match(dead[[1]]$reason, "sku-404", fixed = TRUE)

  # The read model is eventually consistent: still the old stock...
  expect_equal(in_stock(shop, "living"), TRUE)
  expect_equal(shop$projector$lag(), 2)
  shop$projector$project()
  # ...until the projection runs.
  expect_equal(in_stock(shop, "living"), FALSE)
  expect_equal(in_stock(shop, "kitchen"), TRUE)

  # Fix the cause (the product now exists), then redrive the dead letter.
  shop$catalog$create_product("sku-404", "Kettle", "kitchen", 1200)
  shop$catalog$adjust_stock("sku-404", 5)
  expect_equal(shop$dlq$redrive(shop$queue), 1)
  expect_equal(vapply(shop$consumer$drain(), function(d) d$outcome, ""), "acked")
  expect_equal(shop$billing$value("c1"), 6400)
  shop$projector$project()
  expect_equal(vapply(shop$view$list_category("kitchen"), function(r) r$sku, ""), c("sku-1", "sku-404"))
})

test_that("relaying twice publishes nothing new", {
  shop <- new_shop()
  place(shop, "o1", "c1", 1200, "sku-1")
  relay(shop)
  relay(shop)
  expect_equal(shop$queue$depth(), 1)
})
