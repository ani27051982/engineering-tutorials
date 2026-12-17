# Adapter pattern: make an existing class with the "wrong" interface usable
# where a different interface is expected, without changing either side.
#
# Target interface : TemperatureSensor$read_celsius()
# Adaptee          : LegacyFahrenheitSensor$read_fahrenheit()  (cannot change)
# Adapter          : FahrenheitSensorAdapter wraps the adaptee and converts.
#
# Author: Animesh Kumar Dubey

#' Target interface: anything that reports a temperature in Celsius.
#'
#' R has no interfaces; an abstract R6 base class whose methods stop() plays
#' that role and documents the contract.
TemperatureSensor <- R6::R6Class(
  "TemperatureSensor",
  public = list(
    #' @description Current temperature in degrees Celsius.
    #' @return Numeric scalar.
    read_celsius = function() stop("read_celsius() is abstract"),

    #' @description Human-readable sensor id.
    #' @return String.
    sensor_id = function() stop("sensor_id() is abstract")
  )
)

#' A sensor that already speaks Celsius (no adapter needed).
CelsiusSensor <- R6::R6Class(
  "CelsiusSensor",
  inherit = TemperatureSensor,
  public = list(
    #' @description Create a sensor with a fixed reading.
    #' @param id Sensor id.
    #' @param celsius Reading in Celsius.
    initialize = function(id, celsius) {
      private$id <- id
      private$value <- celsius
    },
    #' @description Reading in Celsius.
    #' @return Numeric.
    read_celsius = function() private$value,
    #' @description Sensor id.
    #' @return String.
    sensor_id = function() private$id
  ),
  private = list(id = NULL, value = NULL)
)

#' Third-party/legacy sensor that only reports Fahrenheit (the adaptee).
LegacyFahrenheitSensor <- R6::R6Class(
  "LegacyFahrenheitSensor",
  public = list(
    #' @description Create the legacy sensor.
    #' @param serial Vendor serial number.
    #' @param fahrenheit Current reading in Fahrenheit.
    initialize = function(serial, fahrenheit) {
      private$serial <- serial
      private$reading <- fahrenheit
    },
    #' @description Vendor API: reading in Fahrenheit.
    #' @return Numeric.
    read_fahrenheit = function() private$reading,
    #' @description Vendor API: serial number.
    #' @return String.
    get_serial = function() private$serial,
    #' @description Simulate the environment changing.
    #' @param fahrenheit New reading.
    #' @return The sensor, invisibly.
    update = function(fahrenheit) {
      private$reading <- fahrenheit
      invisible(self)
    }
  ),
  private = list(serial = NULL, reading = NULL)
)

#' Convert Fahrenheit to Celsius.
#'
#' @param f Degrees Fahrenheit (numeric vector).
#' @return Degrees Celsius.
fahrenheit_to_celsius <- function(f) (f - 32) * 5 / 9

#' Object adapter: exposes a LegacyFahrenheitSensor as a TemperatureSensor.
#'
#' It holds a *reference* to the legacy sensor and converts on every read,
#' so it never goes stale when the underlying reading changes.
FahrenheitSensorAdapter <- R6::R6Class(
  "FahrenheitSensorAdapter",
  inherit = TemperatureSensor,
  public = list(
    #' @description Wrap a legacy sensor.
    #' @param legacy A LegacyFahrenheitSensor.
    initialize = function(legacy) {
      if (!inherits(legacy, "LegacyFahrenheitSensor")) stop("legacy must be a LegacyFahrenheitSensor")
      private$legacy <- legacy
    },
    #' @description Reading converted to Celsius.
    #' @return Numeric.
    read_celsius = function() fahrenheit_to_celsius(private$legacy$read_fahrenheit()),
    #' @description Id derived from the vendor serial.
    #' @return String.
    sensor_id = function() paste0("legacy-", private$legacy$get_serial())
  ),
  private = list(legacy = NULL)
)

#' Client code written only against TemperatureSensor.
#'
#' @param sensors List of TemperatureSensor objects (adapted or native).
#' @return Mean temperature in Celsius.
average_celsius <- function(sensors) {
  if (length(sensors) == 0) stop("need at least one sensor")
  ok <- vapply(sensors, function(s) inherits(s, "TemperatureSensor"), logical(1))
  if (!all(ok)) stop("every sensor must implement TemperatureSensor (wrap legacy ones in an adapter)")
  mean(vapply(sensors, function(s) s$read_celsius(), numeric(1)))
}

# ---- Demo: run this file as a script ---------------------------------------

#' Demo of the Adapter lesson: runs only when this file is executed.
#'
#' Wraps a LegacyFahrenheitSensor in FahrenheitSensorAdapter so it can be
#' averaged with native Celsius sensors, and shows the error for an unwrapped one.
#'
#' Run it from designpatterns/r (any working directory works):
#'   Rscript structural/adapter/adapter.R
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

  cat("== Adapter ==\n")
  native <- CelsiusSensor$new("lab-1", 21)
  legacy <- LegacyFahrenheitSensor$new("F-77", 212)
  adapted <- FahrenheitSensorAdapter$new(legacy)
  show("legacy$read_fahrenheit()", legacy$read_fahrenheit())
  show("adapter$read_celsius() / sensor_id()", c(adapted$read_celsius(), adapted$sensor_id()))
  # The adapter reads through on every call, so it never goes stale.
  legacy$update(32)
  show("legacy$update(32); adapter$read_celsius()", adapted$read_celsius())
  show("average_celsius(list(native 21 C, adapted 0 C))", average_celsius(list(native, adapted)))
  # Error paths: an empty list, and a legacy sensor that was not adapted.
  show("average_celsius(list())", attempt(average_celsius(list())))
  show("average_celsius(list(native, legacy))", attempt(average_celsius(list(native, legacy))))
})
