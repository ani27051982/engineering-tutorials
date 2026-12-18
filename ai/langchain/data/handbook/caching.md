# Catalog caching
<!-- Author: Animesh Kumar Dubey -->

## Time to live
Product catalog entries are cached in Redis with a time to live of 5 minutes.

## Stampede protection
Concurrent misses for the same product are coalesced so that only one request reaches the database.

## Invalidation
A price change event invalidates the cached product entry immediately.
