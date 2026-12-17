/**
 * The saga pattern at production scale: an order saga (reserve inventory, charge payment,
 * book shipping) run by orchestration and by choreography over a faulty in-process bus,
 * with a durable saga log, partitioned orchestrators holding leases with fencing tokens,
 * idempotent participants, per-step timeouts with jittered retries and a stuck-saga
 * sweeper. Everything runs on a virtual clock for the simulation and the tests, or in real
 * time behind the HTTP API ({@link com.tutorials.saga.SagaApplication}).
 *
 * @author Animesh Kumar Dubey
 */
package com.tutorials.saga;
