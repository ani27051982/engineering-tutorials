# Unit tests: Abstract Factory (themed widget kit).
#
# Author: Animesh Kumar Dubey

test_that("each factory makes one family", {
  for (theme in themes()) {
    f <- factory_for(theme)
    expect_equal(f$theme(), theme)
    expect_equal(f$create_button("OK")$theme(), theme)
    expect_equal(f$create_checkbox("Remember me", TRUE)$theme(), theme)
  }
  expect_s3_class(LightThemeFactory$new()$create_button("OK"), "LightButton")
  expect_s3_class(DarkThemeFactory$new()$create_checkbox("x"), "DarkCheckbox")
  expect_s3_class(DarkThemeFactory$new()$create_checkbox("x"), "Checkbox")
})

test_that("widgets render as text and checkboxes toggle", {
  expect_equal(factory_for("light")$create_button("OK")$render(), "[Light Button: OK]")
  c <- factory_for("dark")$create_checkbox("Remember me", TRUE)
  expect_equal(c$render(), "[Dark Checkbox: x Remember me]")
  c$toggle()
  expect_false(c$is_checked())
  expect_equal(c$render(), "[Dark Checkbox: _ Remember me]")
})

test_that("labels are kept verbatim but must not be blank", {
  b <- factory_for("dark")$create_button(" Go ")
  expect_equal(b$label(), " Go ")
  expect_equal(b$render(), "[Dark Button:  Go ]")
  for (label in c("", "   ", "\t")) {
    expect_error(factory_for("light")$create_button(label), class = "blank_label_error")
    expect_error(factory_for("dark")$create_checkbox(label, TRUE), class = "blank_label_error")
  }
  expect_error(factory_for("dark")$create_button(NA_character_), class = "blank_label_error")
})

test_that("factory_for trims and ignores case", {
  for (name in c("Dark", "  dark ", "DARK")) expect_equal(factory_for(name)$theme(), "dark")
})

test_that("unknown or blank theme names are errors", {
  for (name in c("blue", "", "   ", "lightdark")) {
    expect_error(factory_for(name), class = "unknown_theme_error")
  }
  expect_error(factory_for("neon"), "dark, light")
  expect_error(factory_for(NULL), class = "unknown_theme_error")
})

test_that("themes() is sorted", {
  expect_equal(themes(), c("dark", "light"))
})

test_that("the login dialog builds every widget through one factory", {
  d <- LoginDialog$new(factory_for("light"))
  expect_equal(d$theme(), "light")
  expect_equal(d$render(), c("[Light Checkbox: _ Remember me]", "[Light Button: Log in]", "[Light Button: Cancel]"))
  d$toggle_remember()
  expect_equal(d$render()[[1]], "[Light Checkbox: x Remember me]")
  expect_error(LoginDialog$new("light"), "WidgetFactory")
})
