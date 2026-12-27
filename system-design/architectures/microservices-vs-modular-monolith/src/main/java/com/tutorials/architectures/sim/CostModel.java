package com.tutorials.architectures.sim;

/**
 * What each piece of work costs in the simulation, in microseconds. The domain work (CPU
 * to render a product, database time to reserve stock) is the same in both architectures;
 * the microservices add, per RPC, a network round trip and the CPU to serialise and parse
 * the request and the response on both sides, and per internal call 0.2 to 0.3 ms of request
 * handling in the called service (in {@code Capacity} and {@code Simulation}).
 *
 * @param productCpu     CPU to build a product page answer
 * @param productDb      database time to read a product
 * @param cartAddCpu     CPU of an add-to-cart
 * @param cartWriteDb    database time to write a cart
 * @param validateDb     database time for the catalog check of an add-to-cart
 * @param checkoutCpu    CPU of the checkout logic (orchestration, totals), split over its steps
 * @param cartReadDb     database time to read a cart
 * @param pricesDb       database time to read prices
 * @param reserveDb      database time to reserve stock
 * @param stockCommitDb  database time to sell held stock
 * @param orderWriteDb   database time to write an order or a saga log step
 * @param paymentDb      database time to write a payment row
 * @param monolithTxDb   database time of the monolith's checkout transaction (stock, order,
 *                       cart in one commit)
 * @param pspMean        mean payment provider latency
 * @param pspTailFactor  how much slower the slowest 1% of provider calls are
 * @param pspTimeout     the payments module's client timeout to the provider
 * @param pspSlow        provider latency during the slow window
 * @param networkOneWay  one-way network latency between two services
 * @param callerSerCpu   CPU on the caller per RPC (serialise the request, parse the response)
 * @param calleeSerCpu   CPU on the callee per RPC (parse the request, serialise the response)
 * @param gatewayCpu     CPU of the gateway per request (routing, auth); the monolith does the
 *                       same work in-process ({@code parseCpu})
 * @param parseCpu       CPU of request parsing, auth and routing inside the monolith
 * @param rpcTimeout     deadline of a short internal RPC
 * @param paymentRpcTimeout deadline of the orders to payments RPC (above the provider timeout)
 * @param checkoutRpcTimeout deadline of the gateway to orders RPC
 * @author Animesh Kumar Dubey
 */
public record CostModel(long productCpu, long productDb, long cartAddCpu, long cartWriteDb, long validateDb,
                        long checkoutCpu, long cartReadDb, long pricesDb, long reserveDb, long stockCommitDb,
                        long orderWriteDb, long paymentDb, long monolithTxDb, long pspMean, double pspTailFactor,
                        long pspTimeout, long pspSlow, long networkOneWay, long callerSerCpu, long calleeSerCpu,
                        long gatewayCpu, long parseCpu, long rpcTimeout, long paymentRpcTimeout,
                        long checkoutRpcTimeout) {

    /** @return the numbers used in the lesson (see the README's cost table) */
    public static CostModel standard() {
        return new CostModel(
                1_800, 800, 700, 500, 300,
                1_200, 400, 600, 1_000, 800,
                600, 400, 2_500, 80_000, 4.0,
                2_000_000, 2_500_000, 250, 100, 150,
                300, 200, 500_000, 2_500_000,
                3_000_000);
    }
}
