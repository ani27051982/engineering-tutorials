# Source every design-pattern topic file in a fixed, documented order.
#
# Usage (from this folder):
#   source("load_all.R")                 # into the global environment
#   env <- new.env(); source("load_all.R", local = env)
#
# Most files are self-contained. A few microservices lessons reuse helpers
# from earlier files (http_response() and prefix_matches() from apigateway.R,
# stable_bucket() from canary.R), so keep this order. A stable order also
# keeps any accidental name clash deterministic: later files win.
#
# Author: Animesh Kumar Dubey

library(R6)

#' Topic files, relative to this folder, in load order.
DESIGN_PATTERN_FILES <- c(
  "creational/singleton/singleton.R",
  "creational/factorymethod/factorymethod.R",
  "creational/builder/builder.R",
  "creational/prototype/prototype.R",
  "creational/abstractfactory/abstractfactory.R",
  "structural/adapter/adapter.R",
  "structural/decorator/decorator.R",
  "structural/facade/facade.R",
  "structural/proxy/proxy.R",
  "structural/bridge/bridge.R",
  "structural/composite/composite.R",
  "structural/flyweight/flyweight.R",
  "behavioral/strategy/strategy.R",
  "behavioral/observer/observer.R",
  "behavioral/command/command.R",
  "behavioral/state/state.R",
  "behavioral/chainofresponsibility/chainofresponsibility.R",
  "behavioral/iterator/iterator.R",
  "behavioral/mediator/mediator.R",
  "behavioral/memento/memento.R",
  "behavioral/templatemethod/templatemethod.R",
  "behavioral/visitor/visitor.R",
  "behavioral/interpreter/interpreter.R",
  "microservices/apigateway/apigateway.R",
  "microservices/circuitbreaker/circuitbreaker.R",
  "microservices/retry/retry.R",
  "microservices/saga/saga.R",
  "microservices/outbox/outbox.R",
  "microservices/bulkhead/bulkhead.R",
  "microservices/ratelimiter/ratelimiter.R",
  "microservices/timeout/timeout.R",
  "microservices/fallback/fallback.R",
  "microservices/healthcheck/healthcheck.R",
  "microservices/databaseperservice/databaseperservice.R",
  "microservices/cqrs/cqrs.R",
  "microservices/eventsourcing/eventsourcing.R",
  "microservices/idempotentconsumer/idempotentconsumer.R",
  "microservices/deadletterqueue/deadletterqueue.R",
  "microservices/servicediscovery/servicediscovery.R",
  "microservices/apicomposition/apicomposition.R",
  "microservices/backendforfrontend/backendforfrontend.R",
  "microservices/pubsub/pubsub.R",
  "microservices/sidecar/sidecar.R",
  "microservices/stranglerfig/stranglerfig.R",
  "microservices/bluegreen/bluegreen.R",
  "microservices/canary/canary.R",
  "microservices/featureflags/featureflags.R",
  "microservices/distributedtracing/distributedtracing.R",
  "microservices/logaggregation/logaggregation.R",
  "microservices/correlationid/correlationid.R"
)

# Folder containing this file. source() keeps the file name in a local
# variable `ofile` of its own call frame; we look for the innermost such frame
# and fall back to the working directory when the file was run another way.
DESIGN_PATTERNS_ROOT <- local({
  root <- normalizePath(".")
  for (i in rev(seq_len(sys.nframe()))) {
    ofile <- sys.frame(i)$ofile
    if (is.character(ofile)) {
      root <- dirname(normalizePath(ofile))
      break
    }
  }
  root
})

for (.dp_file in DESIGN_PATTERN_FILES) {
  # environment() is the env this script is being sourced into.
  source(file.path(DESIGN_PATTERNS_ROOT, .dp_file), local = environment())
}
rm(.dp_file)
