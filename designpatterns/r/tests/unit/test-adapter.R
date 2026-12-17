# Unit tests: Adapter (Fahrenheit legacy sensor -> Celsius interface).
#
# Author: Animesh Kumar Dubey

test_that("conversion formula is correct at known points", {
  expect_equal(fahrenheit_to_celsius(32), 0)
  expect_equal(fahrenheit_to_celsius(212), 100)
  expect_equal(fahrenheit_to_celsius(-40), -40)
})

test_that("adapter exposes the target interface", {
  legacy <- LegacyFahrenheitSensor$new("SN-1", 98.6)
  adapted <- FahrenheitSensorAdapter$new(legacy)
  expect_s3_class(adapted, "TemperatureSensor")
  expect_equal(adapted$read_celsius(), 37, tolerance = 1e-9)
  expect_equal(adapted$sensor_id(), "legacy-SN-1")
})

test_that("adapter reads through, so it never goes stale", {
  legacy <- LegacyFahrenheitSensor$new("SN-2", 50)
  adapted <- FahrenheitSensorAdapter$new(legacy)
  expect_equal(adapted$read_celsius(), 10)
  legacy$update(68)
  expect_equal(adapted$read_celsius(), 20)
})

test_that("client code mixes native and adapted sensors", {
  sensors <- list(CelsiusSensor$new("c1", 20), FahrenheitSensorAdapter$new(LegacyFahrenheitSensor$new("f1", 86)))
  expect_equal(average_celsius(sensors), 25)
})

test_that("client rejects an unadapted legacy sensor and empty input", {
  expect_error(average_celsius(list(LegacyFahrenheitSensor$new("x", 1))), "adapter")
  expect_error(average_celsius(list()), "at least one")
  expect_error(FahrenheitSensorAdapter$new(CelsiusSensor$new("c", 1)), "LegacyFahrenheitSensor")
})

test_that("the abstract interface cannot be used directly", {
  expect_error(TemperatureSensor$new()$read_celsius(), "abstract")
})
