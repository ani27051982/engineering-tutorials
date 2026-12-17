# Regression: fixtures/regression/bridge.json. One fresh device and remote
# per case; each op's result is the device status afterwards, or "error".
#
# Author: Animesh Kumar Dubey

fx <- load_fixture("bridge")
new_device <- function(kind) switch(kind, tv = Tv$new(), radio = Radio$new())
# Fixture op name -> remote method name.
buttons <- c(power = "toggle_power", volume_up = "volume_up", volume_down = "volume_down",
             channel_up = "channel_up", channel_down = "channel_down", mute = "mute", tune = "tune")

test_that("bridge fixture: device defaults and volume step", {
  expect_equal(VOLUME_STEP, fx$volume_step)
  for (kind in names(fx$devices)) {
    d <- new_device(kind)
    spec <- fx$devices[[kind]]
    expect_equal(list(d$name(), d$volume(), d$channel_count()), list(spec$name, spec$volume, spec$channels))
  }
})

for (case in fx$cases) {
  test_that(sprintf("bridge fixture: %s", case$name), {
    remote <- switch(case$remote,
      basic = BasicRemote$new(new_device(case$device)),
      advanced = AdvancedRemote$new(new_device(case$device))
    )
    for (i in seq_along(case$ops)) {
      op <- case$ops[[i]]
      button <- remote[[buttons[[op[[1]]]]]]
      got <- if (is.null(button)) {
        "error" # the basic remote has no mute or tune button
      } else {
        tryCatch({
          do.call(button, op[-1])
          remote$device()$status()
        }, no_such_channel_error = function(e) "error")
      }
      expect_equal(got, case$expected[[i]], info = sprintf("op %d %s", i, op[[1]]))
    }
  })
}
