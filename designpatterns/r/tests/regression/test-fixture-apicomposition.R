# Regression: fixtures/regression/apicomposition.json.
# `failing` lists downstream services that throw; a missing record throws too.
#
# Author: Animesh Kumar Dubey

fx <- load_fixture("apicomposition")
ds <- fx$downstream

#' Downstream services over the fixture data.
fixture_services <- function(failing) {
  check <- function(service, record) {
    if (service %in% failing || is.null(record)) stop(service, " unavailable")
    record
  }
  list(
    users = list(get_user = function(id) list(id = id, name = check("users", ds$users[[id]])$name)),
    orders = list(get_order = function(id) {
      o <- check("orders", ds$orders[[id]])
      items <- lapply(o$items, function(it) list(sku = it[[1]], quantity = it[[2]], unit_price_cents = it[[3]]))
      list(id = id, user_id = o$user_id, items = items)
    }),
    recommendations = list(recommend = function(id) {
      unlist(check("recommendations", ds$recommendations[[id]]))
    })
  )
}

for (case in fx$cases) {
  test_that(sprintf("api composition fixture: %s", case$name), {
    s <- fixture_services(unlist(case$failing))
    composer <- OrderDetailsComposer$new(s$users, s$orders, s$recommendations)
    got <- tryCatch({
      d <- composer$get_order_details(case$user_id, case$order_id)
      list(order_id = d$order_id, user_name = d$user_name, total_cents = d$total_cents,
           item_count = d$item_count,
           # The fixture keeps JSON arrays as lists; NULL stays NULL.
           recommendations = if (is.null(d$recommendations)) NULL else as.list(d$recommendations),
           errors = as.list(d$errors))
    }, composition_error = function(e) "error")
    expect_equal(got, case$expected)
  })
}
