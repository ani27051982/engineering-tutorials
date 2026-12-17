# Bridge pattern: remote controls (the abstraction) over devices (the
# implementation). BasicRemote and AdvancedRemote hold a Device and use only
# the Device interface, so the same remote drives a Tv or a Radio, and a new
# remote or a new device is one new class instead of one per combination.
#
# Behaviour matches fixtures/regression/bridge.json.
#
# Author: Animesh Kumar Dubey

#' How much volume_up() / volume_down() change the volume.
VOLUME_STEP <- 10L

#' The implementation side: primitive operations every device supports.
#' Concrete devices only choose their name and starting values.
Device <- R6::R6Class(
  "Device",
  public = list(
    #' @description Create a switched-off device on channel 1.
    #' @param name Display name.
    #' @param volume Starting volume (0..100).
    #' @param channels Number of channels.
    initialize = function(name, volume, channels) {
      private$device_name <- name
      private$vol <- volume
      private$channels <- channels
    },
    #' @description Display name, e.g. "Tv".
    #' @return String.
    name = function() private$device_name,
    #' @description Whether the device is switched on.
    #' @return Logical.
    is_enabled = function() private$on,
    #' @description Switch on.
    #' @return Nothing (invisible NULL).
    enable = function() invisible(private$on <- TRUE),
    #' @description Switch off; volume and channel are kept.
    #' @return Nothing (invisible NULL).
    disable = function() invisible(private$on <- FALSE),
    #' @description Current volume.
    #' @return Integer 0..100.
    volume = function() private$vol,
    #' @description Set the volume, clamped to 0..100. The device clamps
    #'   because it owns its physical range; a remote could forget.
    #' @param volume Requested volume.
    #' @return Nothing (invisible NULL).
    set_volume = function(volume) {
      private$vol <- as.integer(max(0, min(100, volume)))
      invisible(NULL)
    },
    #' @description Current channel.
    #' @return Integer 1..channel_count().
    channel = function() private$chan,
    #' @description Tune to `channel`; outside 1..channel_count() it raises
    #'   no_such_channel_error and changes nothing.
    #' @param channel Channel number.
    #' @return Nothing (invisible NULL).
    set_channel = function(channel) {
      if (!is.numeric(channel) || length(channel) != 1 || is.na(channel) ||
          channel != round(channel) || channel < 1 || channel > private$channels) {
        stop(errorCondition(sprintf("%s has no channel %s", private$device_name, format(channel)),
                            class = "no_such_channel_error"))
      }
      private$chan <- as.integer(channel)
      invisible(NULL)
    },
    #' @description Number of channels.
    #' @return Integer.
    channel_count = function() private$channels,
    #' @description Status line.
    #' @return For example "Tv: on, volume 30, channel 1".
    status = function() {
      sprintf("%s: %s, volume %d, channel %d", private$device_name,
              if (private$on) "on" else "off", private$vol, private$chan)
    }
  ),
  private = list(device_name = NULL, on = FALSE, vol = 0L, chan = 1L, channels = 1L)
)

#' A TV: off, volume 30, channel 1, 99 channels.
Tv <- R6::R6Class("Tv", inherit = Device, public = list(
  #' @description Create a switched-off TV.
  initialize = function() super$initialize("Tv", 30L, 99L)
))

#' A radio: off, volume 20, channel 1, 5 preset channels.
Radio <- R6::R6Class("Radio", inherit = Device, public = list(
  #' @description Create a switched-off radio.
  initialize = function() super$initialize("Radio", 20L, 5L)
))

#' The abstraction. Its only link to the device is the `Device` interface
#' (the bridge). While the device is off every button but power is ignored:
#' nothing changes and nothing is validated.
BasicRemote <- R6::R6Class(
  "BasicRemote",
  public = list(
    #' @description Create a remote for any device.
    #' @param device A Device.
    initialize = function(device) {
      if (!inherits(device, "Device")) stop("device must be a Device")
      private$dev <- device
    },
    #' @description The device this remote controls.
    #' @return The Device.
    device = function() private$dev,
    #' @description Switch the device on or off.
    #' @return Nothing (invisible NULL).
    toggle_power = function() {
      if (private$dev$is_enabled()) private$dev$disable() else private$dev$enable()
      invisible(NULL)
    },
    #' @description Volume up by VOLUME_STEP; the device clamps.
    #' @return Nothing (invisible NULL).
    volume_up = function() {
      if (private$dev$is_enabled()) private$dev$set_volume(private$dev$volume() + VOLUME_STEP)
      invisible(NULL)
    },
    #' @description Volume down by VOLUME_STEP; the device clamps.
    #' @return Nothing (invisible NULL).
    volume_down = function() {
      if (private$dev$is_enabled()) private$dev$set_volume(private$dev$volume() - VOLUME_STEP)
      invisible(NULL)
    },
    #' @description Next channel, wrapping from the last to 1.
    #' @return Nothing (invisible NULL).
    channel_up = function() {
      d <- private$dev
      if (d$is_enabled()) d$set_channel(if (d$channel() >= d$channel_count()) 1L else d$channel() + 1L)
      invisible(NULL)
    },
    #' @description Previous channel, wrapping from 1 to the last. Written out
    #'   (not with %%) so the rule reads the same in every language.
    #' @return Nothing (invisible NULL).
    channel_down = function() {
      d <- private$dev
      if (d$is_enabled()) d$set_channel(if (d$channel() <= 1L) d$channel_count() else d$channel() - 1L)
      invisible(NULL)
    }
  ),
  private = list(dev = NULL)
)

#' A refined abstraction: every BasicRemote button plus mute() and tune().
AdvancedRemote <- R6::R6Class(
  "AdvancedRemote",
  inherit = BasicRemote,
  public = list(
    #' @description Volume to 0 (ignored while the device is off).
    #' @return Nothing (invisible NULL).
    mute = function() {
      if (private$dev$is_enabled()) private$dev$set_volume(0L)
      invisible(NULL)
    },
    #' @description Jump to `channel` (ignored, and not validated, while the
    #'   device is off; otherwise no_such_channel_error when out of range).
    #' @param channel Channel number.
    #' @return Nothing (invisible NULL).
    tune = function(channel) {
      if (private$dev$is_enabled()) private$dev$set_channel(channel)
      invisible(NULL)
    }
  )
)

# ---- Demo: run this file as a script ---------------------------------------

#' Demo of the Bridge lesson: runs only when this file is executed.
#'
#' Drives a Tv with a BasicRemote and a Radio with an AdvancedRemote (and swaps
#' them), so one remote class works with any Device, plus the bad-channel error.
#'
#' Run it from designpatterns/r (any working directory works):
#'   Rscript structural/bridge/bridge.R
#'
#' load_all.R, run_tests.R, source() and sys.source() all evaluate this file
#' inside a function call, so sys.nframe() is above 0 there and the block is
#' skipped; only `Rscript <file>` runs it at the top level (frame 0). The demo
#' lives in local(), so it adds no top-level names.
if (sys.nframe() == 0L) local({
  # Walk up from this script's own path to the folder holding load_all.R,
  # then load every lesson into this local scope (some lessons reuse helpers
  # from others, e.g. http_response() from apigateway.R).
  script <- grep("^--file=", commandArgs(trailingOnly = FALSE), value = TRUE)
  dir <- if (length(script)) dirname(normalizePath(sub("^--file=", "", script[[1]]))) else getwd()
  while (!file.exists(file.path(dir, "load_all.R"))) {
    if (dirname(dir) == dir) stop("load_all.R not found above this script")
    dir <- dirname(dir)
  }
  source(file.path(dir, "load_all.R"), local = environment())
  # Print one "step -> result" line; catch an error and print it instead.
  show <- function(step, value) {
    text <- vapply(as.list(value), function(v) paste(format(v, scientific = FALSE, trim = TRUE), collapse = " "), "")
    cat(step, " -> ", if (length(text)) paste(text, collapse = ", ") else "(none)", "\n", sep = "")
  }
  attempt <- function(expr) tryCatch(expr, error = function(e) paste("error:", conditionMessage(e)))

  cat("== Bridge ==\n")
  tv <- Tv$new()
  remote <- BasicRemote$new(tv)
  show("new Tv", tv$status())
  # Remotes ignore buttons while the device is off.
  remote$volume_up()
  show("volume_up() while off", tv$status())
  remote$toggle_power(); remote$volume_up(); remote$channel_down()
  show("toggle_power(), volume_up(), channel_down() (wraps 1 to 99)", tv$status())
  radio <- Radio$new()
  adv <- AdvancedRemote$new(radio)
  adv$toggle_power(); adv$tune(5); adv$channel_up(); adv$mute()
  show("Radio via AdvancedRemote: on, tune(5), channel_up() (wraps to 1), mute()", radio$status())
  # The same AdvancedRemote class drives the Tv too: no TvAdvancedRemote needed.
  tv_adv <- AdvancedRemote$new(tv)
  for (i in 1:10) tv_adv$volume_up()
  show("AdvancedRemote on the Tv, volume_up() x10 (clamped at 100)", tv$status())
  show("radio remote tune(9) (Radio has 5 channels)", attempt(adv$tune(9)))
  show("BasicRemote$new('tv')", attempt(BasicRemote$new("tv")))
})
