# Unit tests: Mediator (chat room).
#
# Author: Animesh Kumar Dubey

#' A room with these members joined in order; returns list(room, users).
room_of <- function(names) {
  room <- ChatRoom$new()
  users <- lapply(names, function(n) User$new(n, room))
  names(users) <- names
  for (u in users) room$join(u)
  list(room = room, users = users)
}

test_that("broadcast reaches everyone but the sender, in join order", {
  s <- room_of(c("alice", "bob", "carol"))
  expect_equal(s$room$members(), c("alice", "bob", "carol"))
  expect_equal(s$users$bob$send("hello"), 2)
  expect_equal(s$users$alice$received(), "bob: hello")
  expect_equal(s$users$carol$received(), "bob: hello")
  expect_length(s$users$bob$received(), 0)
})

test_that("a lone sender reaches nobody", {
  s <- room_of("alice")
  expect_equal(s$users$alice$send("echo?"), 0)
  expect_length(s$users$alice$received(), 0)
})

test_that("a direct message reaches only the recipient", {
  s <- room_of(c("alice", "bob", "carol"))
  expect_null(s$users$alice$send_to("bob", "psst"))
  expect_equal(s$users$bob$received(), "alice (direct): psst")
  expect_length(s$users$carol$received(), 0)
})

test_that("outsiders, absent recipients and messages to yourself are rejected", {
  s <- room_of("alice")
  mallory <- User$new("mallory", s$room)
  expect_error(mallory$send("spam"), class = "membership_error")
  expect_error(mallory$send_to("alice", "spam"), class = "membership_error")
  expect_error(s$users$alice$send_to("dave", "hi"), class = "membership_error")
  expect_error(s$users$alice$send_to("alice", "me"), class = "self_message_error")
  expect_length(s$users$alice$received(), 0)
})

test_that("joining twice and leaving when absent are errors", {
  s <- room_of("alice")
  expect_error(s$room$join(s$users$alice), class = "membership_error")
  twin <- User$new("alice", s$room)
  expect_error(s$room$join(twin), class = "membership_error")
  expect_error(s$room$leave(twin), class = "membership_error")
  s$room$leave(s$users$alice)
  expect_error(s$room$leave(s$users$alice), class = "membership_error")
  expect_equal(s$room$members(), character())
})

test_that("an impostor with a member's name cannot speak for them", {
  s <- room_of(c("alice", "bob"))
  impostor <- User$new("alice", s$room)
  expect_error(impostor$send("I am alice"), class = "membership_error")
  expect_length(s$users$bob$received(), 0)
})

test_that("leaving keeps the log and rejoining goes to the end", {
  s <- room_of(c("alice", "bob", "carol"))
  s$users$bob$send("one")
  s$room$leave(s$users$alice)
  s$users$bob$send("two")
  expect_equal(s$users$alice$received(), "bob: one")
  s$room$join(s$users$alice)
  expect_equal(s$room$members(), c("bob", "carol", "alice"))
  s$users$bob$send("three")
  expect_equal(s$users$alice$received(), c("bob: one", "bob: three"))
})

test_that("received() is a copy the caller cannot use to edit the inbox", {
  s <- room_of(c("alice", "bob"))
  s$users$alice$send("hi")
  log <- s$users$bob$received()
  log[1] <- "tampered"
  expect_equal(s$users$bob$received(), "alice: hi")
})
