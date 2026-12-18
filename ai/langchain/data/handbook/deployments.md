# Deployment process
<!-- Author: Animesh Kumar Dubey -->

## Windows
Production deploys run Tuesday to Thursday between 10:00 and 16:00 UTC.
There is a full deploy freeze from 20 December to 2 January.

## Canary
Every deploy starts as a canary on 5 percent of traffic for 30 minutes.
The canary is promoted only if the error rate stays below 0.5 percent.

## Rollback
Roll back with the command deployctl rollback, which restores the previous release in under 2 minutes.
