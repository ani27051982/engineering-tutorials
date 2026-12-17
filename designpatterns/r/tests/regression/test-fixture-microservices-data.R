# Regression: fixtures/regression/{databaseperservice,cqrs,eventsourcing,
# idempotentconsumer,deadletterqueue}.json.
#
# Each case is an operation script: ops[[i]] is run and its result compared
# with expected[[i]], where NULL means "returns nothing" and "error" means
# "must fail". The rules are in designpatterns/contracts/microservices_data.md.
#
# Author: Animesh Kumar Dubey

# Run every case of `fixture`: `setup(case)` builds fresh objects, and
# `run(state, op, args)` performs one op and returns its result (NULL for none).
replay_fixture <- function(fixture, setup, run) {
  for (case in load_fixture(fixture)$cases) {
    test_that(sprintf("%s fixture: %s", fixture, case$name), {
      state <- setup(case)
      expect_equal(length(case$ops), length(case$expected))
      for (i in seq_along(case$ops)) {
        op <- case$ops[[i]]
        got <- tryCatch(run(state, op[[1]], op[-1]), error = function(e) "error")
        expect_equal(got, case$expected[[i]], info = sprintf("op %d: %s", i, op[[1]]))
      }
    })
  }
}

replay_fixture("databaseperservice",
  setup = function(case) {
    customers <- CustomerService$new()
    list(customers = customers, orders = OrderService$new(customers))
  },
  run = function(s, op, a) {
    switch(op,
      register_customer = { s$customers$register_customer(a[[1]], a[[2]]); NULL },
      place_order = { s$orders$place_order(a[[1]], a[[2]], a[[3]]); NULL },
      cancel_order = { s$orders$cancel_order(a[[1]]); NULL },
      order_status = s$orders$order_status(a[[1]]),
      available_credit = s$customers$available_credit(a[[1]]),
      reserve_credit = { s$customers$reserve_credit(a[[1]], a[[2]], a[[3]]); NULL },
      release_credit = s$customers$release_credit(a[[1]], a[[2]]),
      stop("unknown op ", op))
  })

replay_fixture("cqrs",
  setup = function(case) {
    write <- CatalogWriteModel$new()
    view <- ProductListView$new()
    list(write = write, view = view, projector = CatalogProjector$new(write, view))
  },
  run = function(s, op, a) {
    switch(op,
      create_product = { s$write$create_product(a[[1]], a[[2]], a[[3]], a[[4]]); NULL },
      change_price = { s$write$change_price(a[[1]], a[[2]]); NULL },
      adjust_stock = { s$write$adjust_stock(a[[1]], a[[2]]); NULL },
      project = s$projector$project(),
      lag = s$projector$lag(),
      list_category = s$view$list_category(a[[1]]),
      categories = as.list(s$view$categories()),
      stop("unknown op ", op))
  })

replay_fixture("eventsourcing",
  setup = function(case) {
    store <- EventStore$new()
    list(store = store, accounts = AccountService$new(store))
  },
  run = function(s, op, a) {
    switch(op,
      open = s$accounts$open_account(a[[1]], a[[2]]),
      deposit = s$accounts$deposit(a[[1]], a[[2]]),
      withdraw = s$accounts$withdraw(a[[1]], a[[2]]),
      close = s$accounts$close_account(a[[1]]),
      balance = s$accounts$balance(a[[1]]),
      version = s$store$version(a[[1]]),
      history = as.list(s$accounts$history(a[[1]])),
      append_deposit = s$store$append(a[[1]], a[[2]], list(money_deposited(a[[3]]))),
      stop("unknown op ", op))
  })

replay_fixture("idempotentconsumer",
  setup = function(case) {
    s <- new.env()
    s$now <- 0
    s$fail_next <- FALSE
    # Body "<account>:<amount>": adds the amount; amount <= 0 fails. When
    # armed, it fails after writing (and disarms), so a missing rollback leaks.
    handler <- function(message, tx) {
      parts <- strsplit(message$body, ":", fixed = TRUE)[[1]]
      amount <- as.numeric(parts[[2]])
      if (amount <= 0) stop("invalid amount ", amount)
      tx$put(parts[[1]], tx$get(parts[[1]]) + amount)
      if (s$fail_next) {
        s$fail_next <- FALSE
        stop("simulated failure after the write")
      }
    }
    s$consumer <- IdempotentMessageConsumer$new(handler, function() s$now, case$retention_ms)
    s
  },
  run = function(s, op, a) {
    switch(op,
      handle = s$consumer$handle(Message(a[[1]], a[[2]])),
      fail_next = { s$fail_next <- TRUE; NULL },
      balance = s$consumer$value(a[[1]]),
      advance = { s$now <- s$now + a[[1]]; NULL },
      remembered = s$consumer$remembered(),
      duplicates = s$consumer$duplicates(),
      stop("unknown op ", op))
  })

dlq_fixture <- load_fixture("deadletterqueue")
test_that("deadletterqueue fixture: invalid max_attempts are rejected", {
  for (bad in dlq_fixture$invalid_max_attempts) {
    expect_error(RetryingConsumer$new(WorkQueue$new(), DeadLetterQueue$new(), function(m) NULL, bad),
                 class = "invalid_argument_error")
  }
})

delivery_json <- function(d) list(id = d$message_id, outcome = d$outcome, attempt = d$attempt)

replay_fixture("deadletterqueue",
  setup = function(case) {
    s <- new.env()
    s$fixed <- FALSE
    s$queue <- WorkQueue$new()
    s$dlq <- DeadLetterQueue$new()
    # "poison..." fails until deploy_fix; "flaky:N" fails while attempt <= N.
    handler <- function(m) {
      if (startsWith(m$body, "poison") && !s$fixed) stop("cannot process ", m$body)
      if (startsWith(m$body, "flaky:") && m$attempts <= as.integer(sub("flaky:", "", m$body, fixed = TRUE))) {
        stop("temporary failure")
      }
    }
    s$consumer <- RetryingConsumer$new(s$queue, s$dlq, handler, case$max_attempts)
    s
  },
  run = function(s, op, a) {
    switch(op,
      publish = { s$queue$publish(a[[1]], a[[2]]); NULL },
      process = { d <- s$consumer$process_next(); if (is.null(d)) NULL else delivery_json(d) },
      drain = lapply(s$consumer$drain(), delivery_json),
      dead_letters = lapply(s$dlq$entries(), function(l) {
        list(id = l$message_id, body = l$body, reason = l$reason, attempts = l$attempts)
      }),
      deploy_fix = { s$fixed <- TRUE; NULL },
      redrive = s$dlq$redrive(s$queue),
      depth = s$queue$depth(),
      processed = as.list(s$consumer$acked()),
      stop("unknown op ", op))
  })
