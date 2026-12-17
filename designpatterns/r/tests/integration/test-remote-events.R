# Integration: Bridge + Observer. Two remotes publish their device's status
# after every press on one EventBus; the display subscriber never knows which
# remote or which device produced it.
#
# Author: Animesh Kumar Dubey

test_that("presses on any remote reach the display", {
  bus <- EventBus$new()
  display <- character()
  bus$subscribe("display", "device.status", function(status, topic) display <<- c(display, status))
  tv_remote <- BasicRemote$new(Tv$new())
  radio_remote <- AdvancedRemote$new(Radio$new())
  publish <- function(remote) bus$publish("device.status", remote$device()$status())

  tv_remote$toggle_power(); publish(tv_remote)
  radio_remote$toggle_power(); publish(radio_remote)
  radio_remote$tune(4); publish(radio_remote)
  tv_remote$channel_down(); publish(tv_remote)
  radio_remote$mute(); publish(radio_remote)

  expect_equal(display, c(
    "Tv: on, volume 30, channel 1", "Radio: on, volume 20, channel 1", "Radio: on, volume 20, channel 4",
    "Tv: on, volume 30, channel 99", "Radio: on, volume 0, channel 4"
  ))
})
