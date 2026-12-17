# Integration: Mediator chat room + Memento editor, as a user's compose box.
# The user writes in an Editor, undoes a typo through History and sends
# through the ChatRoom. Sending clears the box, as chat apps do; when the room
# rejects the message the draft is restored from the snapshot taken just
# before the send instead of being lost.
#
# Author: Animesh Kumar Dubey

ComposeBox <- R6::R6Class("ComposeBox", public = list(
  user = NULL, editor = NULL, history = NULL,
  initialize = function(user) {
    self$user <- user
    self$editor <- Editor$new()
    self$history <- History$new(10)
  },
  checkpoint = function() self$history$push(self$editor$save()),
  undo = function() self$editor$restore(self$history$pop()),
  # Send to everyone (to = NULL) or to one member, then clear the box.
  send = function(to = NULL) {
    before_send <- self$editor$save()
    text <- self$editor$text()
    self$editor$move_to(nchar(text))
    self$editor$backspace(nchar(text))
    tryCatch(
      if (is.null(to)) self$user$send(text) else self$user$send_to(to, text),
      membership_error = function(e) {
        self$editor$restore(before_send) # the draft is not lost
        stop(e)
      }
    )
    invisible(TRUE)
  }
))

#' A room with alice and bob joined.
two_person_room <- function() {
  room <- ChatRoom$new()
  alice <- User$new("alice", room)
  bob <- User$new("bob", room)
  room$join(alice)
  room$join(bob)
  list(room = room, alice = alice, bob = bob)
}

test_that("undo a typo, then broadcast the corrected draft", {
  s <- two_person_room()
  box <- ComposeBox$new(s$alice)
  box$editor$type("Meeting at ")
  box$checkpoint()
  box$editor$type("13:00 sharp")
  box$undo()
  box$editor$type("14:00")
  box$send()
  expect_equal(s$bob$received(), "alice: Meeting at 14:00")
  expect_equal(box$editor$text(), "")
  expect_error(box$undo(), class = "empty_history_error")
})

test_that("a rejected direct message restores the draft, cursor included", {
  s <- two_person_room()
  box <- ComposeBox$new(s$alice)
  box$editor$type("see you soon")
  box$editor$move_to(3)
  expect_error(box$send("carol"), class = "membership_error")
  expect_equal(box$editor$text(), "see you soon")
  expect_equal(box$editor$cursor(), 3)
  box$send("bob")
  expect_equal(s$bob$received(), "alice (direct): see you soon")
  expect_equal(box$editor$text(), "")
})

test_that("a recipient leaving mid-conversation keeps the draft", {
  s <- two_person_room()
  box <- ComposeBox$new(s$alice)
  box$editor$type("first")
  box$send("bob")
  s$room$leave(s$bob)
  box$editor$type("second")
  expect_error(box$send("bob"), class = "membership_error")
  expect_equal(box$editor$text(), "second")
  expect_equal(s$bob$received(), "alice (direct): first")
})
