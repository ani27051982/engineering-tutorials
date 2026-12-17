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
