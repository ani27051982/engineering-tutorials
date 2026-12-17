# Integration 6 (R substitute for the localhost HTTP test, which needs an
# HTTP server R's standard library does not have): gateway -> caching proxy
# -> slow service, plus an adapted legacy sensor served through the gateway.
#
# Author: Animesh Kumar Dubey

test_that("gateway reads go through the caching proxy", {
  svc <- SlowDataService$new(list(`sku-1` = "12", `sku-2` = "0"))
  cache <- CachingProxy$new(svc)
  gw <- ApiGateway$new()
  gw$add_route("/stock", "stock")
  gw$register_service("stock", function(req) {
    key <- sub("^/stock/", "", req$path)
    tryCatch(http_response(200L, cache$fetch(key)),
             key_not_found_error = function(e) http_response(404L, conditionMessage(e)))
  })
  for (i in 1:5) expect_equal(gw$handle(list(path = "/stock/sku-1"))$body, "12")
  expect_equal(svc$calls, 1L)
  expect_equal(cache$hits, 4L)
  expect_equal(gw$handle(list(path = "/stock/nope"))$status, 404L)
})

test_that("access control proxy maps to 403 through the gateway", {
  svc <- SlowDataService$new(list(report = "secret"))
  gw <- ApiGateway$new()
  gw$add_route("/admin", "admin")
  gw$register_service("admin", function(req) {
    proxy <- AccessControlProxy$new(svc, role = req$headers$role)
    tryCatch(http_response(200L, proxy$fetch("report")),
             access_denied_error = function(e) http_response(403L, "forbidden"))
  })
  expect_equal(gw$handle(list(path = "/admin/report", headers = list(role = "guest")))$status, 403L)
  expect_equal(gw$handle(list(path = "/admin/report", headers = list(role = "admin")))$body, "secret")
  expect_equal(svc$calls, 1L)
})

test_that("a legacy Fahrenheit sensor is served in Celsius via the adapter", {
  sensors <- list(
    lab = CelsiusSensor$new("lab", 21),
    roof = FahrenheitSensorAdapter$new(LegacyFahrenheitSensor$new("R-9", 50))
  )
  gw <- ApiGateway$new()
  gw$add_route("/sensors", "sensors")
  gw$register_service("sensors", function(req) {
    name <- sub("^/sensors/", "", req$path)
    if (name == "average") return(http_response(200L, format(average_celsius(unname(sensors)))))
    http_response(200L, format(sensors[[name]]$read_celsius()))
  })
  expect_equal(gw$handle(list(path = "/sensors/roof"))$body, "10")
  expect_equal(gw$handle(list(path = "/sensors/average"))$body, "15.5")
})
