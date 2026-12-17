# Unit tests: Bridge (remotes over devices).
#
# Author: Animesh Kumar Dubey

test_that("devices start off with their defaults", {
  expect_equal(Tv$new()$status(), "Tv: off, volume 30, channel 1")
  expect_equal(Tv$new()$channel_count(), 99L)
  expect_equal(Radio$new()$status(), "Radio: off, volume 20, channel 1")
  expect_equal(Radio$new()$channel_count(), 5L)
})

test_that("the device clamps its volume", {
  tv <- Tv$new()
  tv$set_volume(150)
  expect_equal(tv$volume(), 100)
  tv$set_volume(-5)
  expect_equal(tv$volume(), 0)
})

test_that("unknown channels are errors and change nothing", {
  radio <- Radio$new()
  for (c in c(0, -1, 6, 2.5)) expect_error(radio$set_channel(c), class = "no_such_channel_error")
  expect_equal(radio$channel(), 1L)
})

test_that("the same remote class drives any device", {
  for (d in list(Tv$new(), Radio$new())) {
    r <- BasicRemote$new(d)
    r$toggle_power()
    r$volume_up()
    r$channel_up()
    expect_true(d$is_enabled())
    expect_equal(d$channel(), 2L)
  }
})

test_that("buttons are ignored, and not validated, while the device is off", {
  r <- AdvancedRemote$new(Tv$new())
  r$volume_up()
  r$channel_down()
  r$mute()
  expect_no_error(r$tune(500))
  expect_equal(r$device()$status(), "Tv: off, volume 30, channel 1")
})

test_that("a power cycle keeps volume and channel", {
  r <- AdvancedRemote$new(Radio$new())
  r$toggle_power()
  r$tune(3)
  r$volume_up()
  r$toggle_power()
  r$toggle_power()
  expect_equal(r$device()$status(), "Radio: on, volume 30, channel 3")
})

test_that("channels wrap at both ends", {
  r <- BasicRemote$new(Radio$new())
  r$toggle_power()
  r$channel_down()
  expect_equal(r$device()$channel(), 5L)
  r$channel_up()
  expect_equal(r$device()$channel(), 1L)
})

test_that("remote volume steps are clamped by the device", {
  r <- BasicRemote$new(Tv$new())
  r$toggle_power()
  for (i in 1:10) r$volume_up()
  expect_equal(r$device()$volume(), 100)
  for (i in 1:20) r$volume_down()
  expect_equal(r$device()$volume(), 0)
})

test_that("the advanced remote mutes and tunes; the basic one has neither", {
  r <- AdvancedRemote$new(Tv$new())
  r$toggle_power()
  r$mute()
  r$tune(42)
  expect_error(r$tune(100), class = "no_such_channel_error")
  expect_equal(r$device()$status(), "Tv: on, volume 0, channel 42")
  expect_null(BasicRemote$new(Tv$new())$mute)
  expect_error(BasicRemote$new("tv"), "Device")
})
