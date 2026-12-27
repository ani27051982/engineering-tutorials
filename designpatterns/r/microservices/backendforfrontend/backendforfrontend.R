# Backend for Frontend (BFF) pattern: one backend per kind of client.
#
# One general-purpose CatalogService (the product domain service) sits behind
# a MobileBff and a WebBff, and each shapes the same data for its client:
#   mobile  four fields and a thumbnail per product, small pages, next_page
#           for infinite scroll
#   web     full details, bigger numbered pages, related items aggregated
#           server-side so the browser makes one request
#
# Why one general API fits neither: it must send the union of every client's
# fields (the phone downloads descriptions, full-size images and internal
# fields such as stock and weight_grams), one page size is too big for a phone
# and too small for a desktop grid, and the web page needs extra round trips
# for related items.
#
# A product is list(id, name, description, price_cents, image_url, category,
# stock, weight_grams). Behaviour matches
# fixtures/regression/backendforfrontend.json.
#
# Author: Animesh Kumar Dubey

#' The general-purpose product domain service shared by every client.
#'
#' Unknown ids error with class `unknown_product_error`.
CatalogService <- R6::R6Class(
  "CatalogService",
  public = list(
    #' @description Create the catalog.
    #' @param products List of product lists, in the order lists and related
    #'   items use.
    initialize = function(products) {
      private$products <- products
    },

    #' @description Number of products.
    #' @return Integer.
    count = function() length(private$products),

    #' @description Up to `limit` products from `offset` (0-based); empty past
    #'   the end.
    #' @param offset Products to skip.
    #' @param limit Maximum to return.
    #' @return List of products.
    list_products = function(offset, limit) {
      n <- length(private$products)
      if (offset >= n || limit < 1) return(list())
      private$products[(offset + 1):min(n, offset + limit)]
    },

    #' @description One product.
    #' @param id Product id.
    #' @return The product list; errors with `unknown_product_error`.
    get_product = function(id) {
      for (p in private$products) if (identical(p$id, id)) return(p)
      stop(errorCondition(sprintf("unknown product %s", id), class = "unknown_product_error"))
    },

    #' @description Same category, catalog order, the product itself
    #'   excluded, at most `limit`.
    #' @param id Product id.
    #' @param limit Maximum to return.
    #' @return List of products.
    related_products = function(id, limit) {
      product <- self$get_product(id)
      same <- Filter(function(p) p$category == product$category && p$id != product$id, private$products)
      utils::head(same, limit)
    }
  ),
  private = list(products = list())
)

#' The mobile rendition of an image: image_url + "?w=200".
#'
#' @param image_url Full-size image URL.
#' @return Thumbnail URL.
thumbnail_url <- function(image_url) paste0(image_url, "?w=200")

# Pages are 1-based; 0 is the classic off-by-one and is rejected loudly.
bff_offset <- function(page, page_size) {
  if (!is.numeric(page) || page < 1) {
    stop(errorCondition(sprintf("pages start at 1, got %s", format(page)), class = "invalid_page_error"))
  }
  (page - 1) * page_size
}

bff_check_page_size <- function(page_size) {
  if (!is.numeric(page_size) || page_size < 1) {
    stop(errorCondition("page_size must be >= 1", class = "invalid_argument_error"))
  }
}

#' Backend for the mobile app: lean payloads, small pages, thumbnails.
#'
#' @examples
#' catalog <- CatalogService$new(list(list(id = "p1", name = "Shoe", description = "",
#'   price_cents = 8999, image_url = "https://img/p1.jpg", category = "shoes", stock = 0,
#'   weight_grams = 640)))
#' MobileBff$new(catalog)$product_detail("p1")$in_stock # FALSE
MobileBff <- R6::R6Class(
  "MobileBff",
  public = list(
    #' @description Create the BFF.
    #' @param catalog A CatalogService.
    #' @param page_size Products per page (>= 1); phones show few rows.
    initialize = function(catalog, page_size = 2L) {
      bff_check_page_size(page_size)
      private$catalog <- catalog
      private$page_size <- page_size
    },

    #' @description One page for infinite scroll. Past the end: empty page.
    #' @param page 1-based page number.
    #' @return list(items = cards (id, name, price_cents, thumbnail_url),
    #'   next_page = page + 1 when more products follow, else NULL).
    product_list = function(page) {
      offset <- bff_offset(page, private$page_size)
      items <- lapply(private$catalog$list_products(offset, private$page_size), function(p) {
        list(id = p$id, name = p$name, price_cents = p$price_cents, thumbnail_url = thumbnail_url(p$image_url))
      })
      # Compare with the total, not "this page is full": a full last page must
      # not promise a next one.
      more <- offset + private$page_size < private$catalog$count()
      list(items = items, next_page = if (more) page + 1L else NULL)
    },

    #' @description The product screen. in_stock is derived; the stock count
    #'   stays private.
    #' @param id Product id.
    #' @return list(id, name, price_cents, thumbnail_url, in_stock).
    product_detail = function(id) {
      p <- private$catalog$get_product(id)
      list(id = p$id, name = p$name, price_cents = p$price_cents,
           thumbnail_url = thumbnail_url(p$image_url), in_stock = p$stock > 0)
    }
  ),
  private = list(catalog = NULL, page_size = 2L)
)

#' The web view of a product (no stock count, no weight).
#'
#' @param p A product list.
#' @return list(id, name, description, price_cents, image_url, category, in_stock).
web_product_view <- function(p) {
  list(id = p$id, name = p$name, description = p$description, price_cents = p$price_cents,
       image_url = p$image_url, category = p$category, in_stock = p$stock > 0)
}

#' Backend for the website: full details, bigger numbered pages, related
#' items.
WebBff <- R6::R6Class(
  "WebBff",
  public = list(
    #' @description Create the BFF.
    #' @param catalog A CatalogService.
    #' @param page_size Products per page (>= 1).
    #' @param related_limit Related items on a product page.
    initialize = function(catalog, page_size = 4L, related_limit = 3L) {
      bff_check_page_size(page_size)
      if (related_limit < 0) stop(errorCondition("related_limit must be >= 0", class = "invalid_argument_error"))
      private$catalog <- catalog
      private$page_size <- page_size
      private$related_limit <- related_limit
    },

    #' @description A numbered page with totals for a pager. Past the end:
    #'   empty page.
    #' @param page 1-based page number.
    #' @return list(items, page, page_size, total_items, total_pages).
    product_list = function(page) {
      offset <- bff_offset(page, private$page_size)
      total <- private$catalog$count()
      list(items = lapply(private$catalog$list_products(offset, private$page_size), web_product_view),
           page = page, page_size = private$page_size, total_items = total,
           total_pages = ceiling(total / private$page_size))
    },

    #' @description The product page, related items included in one response.
    #' @param id Product id.
    #' @return The web view fields plus `related`, a list of list(id, name,
    #'   price_cents).
    product_detail = function(id) {
      view <- web_product_view(private$catalog$get_product(id))
      related <- lapply(private$catalog$related_products(id, private$related_limit), function(r) {
        list(id = r$id, name = r$name, price_cents = r$price_cents)
      })
      c(view, list(related = related))
    }
  ),
  private = list(catalog = NULL, page_size = 4L, related_limit = 3L)
)

# ---- Demo: run this file as a script ---------------------------------------

#' Demo of the Backend for Frontend lesson: runs only when this file is executed.
#'
#' Serves one CatalogService to two clients: the mobile BFF returns small pages
#' of thumbnails, the web BFF returns full rows, totals and related products.
#'
#' Run it from designpatterns/r (any working directory works):
#'   Rscript microservices/backendforfrontend/backendforfrontend.R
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

  cat("== Backend for Frontend ==\n")
  product <- function(id, name, category, price, stock) list(id = id, name = name, category = category,
    price_cents = price, stock = stock, description = paste("All about", name), image_url = sprintf("https://img.example/%s.jpg", id))
  catalog <- CatalogService$new(list(
    product("p1", "Kettle", "kitchen", 2999, 4), product("p2", "Mug", "kitchen", 899, 0),
    product("p3", "Lamp", "living", 4599, 2), product("p4", "Teapot", "kitchen", 1999, 7),
    product("p5", "Rug", "living", 8999, 1)))
  mobile <- MobileBff$new(catalog, page_size = 2)
  web <- WebBff$new(catalog, page_size = 4, related_limit = 2)
  m1 <- mobile$product_list(1)
  show("mobile product_list(1): ids / next_page", list(paste(vapply(m1$items, function(i) i$id, ""), collapse = " "), m1$next_page))
  show("mobile item fields", names(m1$items[[1]]))
  show("mobile product_list(3): next_page is NULL (last page)", is.null(mobile$product_list(3)$next_page))
  w1 <- web$product_list(1)
  show("web product_list(1): items / total_items / total_pages", c(length(w1$items), w1$total_items, w1$total_pages))
  show("web item fields", names(w1$items[[1]]))
  # Same product, two shapes: the web detail adds related products.
  show("mobile product_detail('p2')", sprintf("%s in_stock=%s", mobile$product_detail("p2")$name, mobile$product_detail("p2")$in_stock))
  show("web product_detail('p1')$related", vapply(web$product_detail("p1")$related, function(r) r$name, ""))
  show("mobile product_list(0)", attempt(mobile$product_list(0)))
  show("web product_detail('p9')", attempt(web$product_detail("p9")))
})
