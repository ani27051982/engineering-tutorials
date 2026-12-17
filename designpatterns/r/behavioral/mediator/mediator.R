# Mediator: users talk to a chat room, never to each other.
#
#   * ChatRoom is the mediator: it owns the membership list (join order is
#     delivery order) and decides who receives what.
#   * User is a colleague: it knows its name, its room and its own inbox, and
#     holds no reference to any other user, so users can join and leave
#     without anyone else changing.
#
# Rules (fixtures/regression/mediator.json, contract designpatterns/contracts/gof2.md):
#   * broadcast delivers "<sender>: <text>" to every other member, in join
#     order, and returns how many received it (never the sender);
#   * direct delivers "<sender> (direct): <text>" to one named member;
#   * a sender or recipient who is not in the room, joining twice and leaving
#     when absent raise `membership_error`; a direct message to yourself
#     raises `self_message_error`;
#   * a user keeps what it received after leaving; rejoining puts it last.
#
# Author: Animesh Kumar Dubey

#' Raise a `membership_error`.
#' @param fmt sprintf format.
#' @param name The user's name.
membership_error <- function(fmt, name) {
  stop(errorCondition(sprintf(fmt, name), class = "membership_error"))
}

#' A chat participant. It only talks to its room.
User <- R6::R6Class(
  "User",
  public = list(
    #' @field name The user's name (unique within a room).
    name = NULL,
    #' @description Create a user bound to `room`. Joining is a separate step.
    #' @param name User name.
    #' @param room A ChatRoom (anything with broadcast() and direct()).
    initialize = function(name, room) {
      self$name <- name
      private$room <- room
    },
    #' @description Broadcast through the room.
    #' @param text Message text.
    #' @return How many members received it.
    send = function(text) private$room$broadcast(self, text),
    #' @description Send to one member, named rather than referenced.
    #' @param recipient_name Name of a member.
    #' @param text Message text.
    #' @return NULL, invisibly.
    send_to = function(recipient_name, text) private$room$direct(self, recipient_name, text),
    #' @description Called by the room to deliver a message. Not for other users.
    #' @param message Formatted message.
    receive = function(message) {
      private$inbox <- c(private$inbox, message)
      invisible(self)
    },
    #' @description Every message delivered to this user, oldest first (a copy).
    #' @return Character vector.
    received = function() private$inbox
  ),
  private = list(room = NULL, inbox = character())
)

#' The concrete mediator: membership plus delivery rules.
ChatRoom <- R6::R6Class(
  "ChatRoom",
  public = list(
    #' @description Add a user at the end of the delivery order.
    #' @param user A User; a member with that name must not be in the room.
    #' @return The room, invisibly.
    join = function(user) {
      if (!is.null(private$find(user$name))) membership_error("%s is already in the room", user$name)
      private$users[[length(private$users) + 1]] <- user
      invisible(self)
    },
    #' @description Remove a member; it keeps the messages it already received.
    #' @param user A member.
    #' @return The room, invisibly.
    leave = function(user) {
      private$require_member(user)
      private$users <- Filter(function(m) !identical(m, user), private$users)
      invisible(self)
    },
    #' @description Member names in join order.
    #' @return Character vector.
    members = function() vapply(private$users, function(m) m$name, character(1)),
    #' @description Deliver "<sender>: <text>" to every member except the sender.
    #' @param sender A member.
    #' @param text Message text.
    #' @return Integer: how many members received it.
    broadcast = function(sender, text) {
      private$require_member(sender)
      # Work on a copy of the list: a receive() that makes someone leave must
      # not change the list being walked. (R's copy-on-modify gives us that.)
      recipients <- Filter(function(m) !identical(m, sender), private$users)
      for (m in recipients) m$receive(sprintf("%s: %s", sender$name, text))
      length(recipients)
    },
    #' @description Deliver "<sender> (direct): <text>" to one member.
    #' @param sender A member.
    #' @param recipient_name Name of another member.
    #' @param text Message text.
    #' @return NULL, invisibly.
    direct = function(sender, recipient_name, text) {
      private$require_member(sender)
      recipient <- private$find(recipient_name)
      if (is.null(recipient)) membership_error("%s is not in the room", recipient_name)
      if (identical(recipient, sender)) {
        stop(errorCondition("cannot send a direct message to yourself", class = "self_message_error"))
      }
      recipient$receive(sprintf("%s (direct): %s", sender$name, text))
      invisible(NULL)
    }
  ),
  private = list(
    users = list(),
    find = function(name) {
      for (m in private$users) if (identical(m$name, name)) return(m)
      NULL
    },
    # Identity, not just the name (identical() on R6 objects compares the
    # environments): an outsider who shares a member's name must not be able
    # to speak for that member.
    require_member = function(user) {
      if (!identical(private$find(user$name), user)) membership_error("%s is not in the room", user$name)
    }
  )
)

# ---- Demo: run this file as a script ---------------------------------------

#' Demo of the Mediator lesson: runs only when this file is executed.
#'
#' Lets users talk through a ChatRoom (broadcast and direct messages) without
#' holding references to each other, then shows the membership errors.
#'
#' Run it from designpatterns/r (any working directory works):
#'   Rscript behavioral/mediator/mediator.R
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

  cat("== Mediator ==\n")
  room <- ChatRoom$new()
  alice <- User$new("alice", room); bob <- User$new("bob", room); carol <- User$new("carol", room)
  room$join(alice); room$join(bob); room$join(carol)
  show("members()", room$members())
  show("alice$send('hi all') reached", alice$send("hi all"))
  bob$send_to("carol", "lunch?")
  show("carol$received()", carol$received())
  show("alice$received()", alice$received())
  # Leaving keeps the inbox; rejoining puts the user last in delivery order.
  room$leave(bob)
  show("bob leaves; carol$send('bye') reached", carol$send("bye"))
  room$join(bob)
  show("bob rejoins; members()", room$members())
  show("bob$received() (kept after leaving)", bob$received())
  show("alice$send_to('alice', ...)", attempt(alice$send_to("alice", "note to self")))
  show("alice$send_to('dave', ...)", attempt(alice$send_to("dave", "hello?")))
  show("room$join(alice) again", attempt(room$join(alice)))
  # An outsider who borrows a member's name cannot speak for that member.
  impostor <- User$new("alice", room)
  show("impostor named 'alice' sends", attempt(impostor$send("I am alice")))
})
