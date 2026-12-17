# Regression: fixtures/regression/mediator.json. Each case is a script of
# join/leave/send/send_to; expected holds every op's result and, at the end,
# every user's received-message log.
#
# Author: Animesh Kumar Dubey

fx <- load_fixture("mediator")

for (case in fx$cases) {
  test_that(sprintf("mediator fixture: %s", case$name), {
    room <- ChatRoom$new()
    users <- list()
    # One User per distinct name, created the first time the name appears.
    user <- function(name) {
      if (is.null(users[[name]])) users[[name]] <<- User$new(name, room)
      users[[name]]
    }
    as_result <- function(expr) {
      tryCatch(expr, membership_error = function(e) "error", self_message_error = function(e) "error")
    }
    results <- list()
    for (op in case$ops) {
      value <- switch(op[[1]],
        join = as_result({ room$join(user(op[[2]])); NULL }),
        leave = as_result({ room$leave(user(op[[2]])); NULL }),
        send = as_result(user(op[[2]])$send(op[[3]])),
        send_to = {
          user(op[[3]]) # the recipient is tracked too, even if it never joins
          as_result(user(op[[2]])$send_to(op[[3]], op[[4]]))
        },
        stop("unknown op ", op[[1]])
      )
      results[length(results) + 1] <- list(value) # list(NULL) keeps a NULL slot
    }
    expect_equal(results, case$expected$results)
    expect_setequal(names(users), names(case$expected$logs))
    for (name in names(users)) {
      expect_equal(users[[name]]$received(), as.character(unlist(case$expected$logs[[name]])),
                   info = name)
    }
  })
}
