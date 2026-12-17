package com.tutorials.java8.collectors;

import java.io.PrintStream;
import java.util.Arrays;
import java.util.Collections;
import java.util.DoubleSummaryStatistics;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * {@link Collectors} (JEP 107, Standard in Java 8): ready-made recipes for the
 * {@code collect} terminal operation.
 *
 * <p>{@code collect} is a <em>mutable reduction</em>: it accumulates elements into a container
 * (list, set, map, string builder). The most useful collectors are:
 * <ul>
 *   <li>{@code toList}, {@code toSet}, {@code toCollection(TreeSet::new)}</li>
 *   <li>{@code joining(", ", "[", "]")}</li>
 *   <li>{@code groupingBy(classifier, [mapFactory], [downstream])}: SQL GROUP BY</li>
 *   <li>{@code partitioningBy(predicate)}: always a map with exactly the keys false and true</li>
 *   <li>{@code toMap(key, value, [merge], [mapFactory])}: throws on duplicate keys unless you give
 *       a merge function</li>
 *   <li>downstream collectors: {@code counting}, {@code summingInt}, {@code averagingDouble},
 *       {@code mapping}, {@code maxBy}, {@code reducing}, {@code collectingAndThen}</li>
 * </ul>
 * The plain {@code groupingBy}/{@code toMap} return a {@code HashMap} with no order guarantee, so
 * this tutorial passes {@code TreeMap::new} whenever it prints a map.
 *
 * @author Animesh Kumar Dubey
 */
public final class CollectorsExample {

    private CollectorsExample() {
    }

    /** A simple immutable sale record (Java 8 has no records, so a final class it is). */
    public static final class Sale {
        private final String region;
        private final String product;
        private final int quantity;
        private final double price;

        /**
         * Creates a sale.
         *
         * @param region sales region
         * @param product product name
         * @param quantity units sold
         * @param price unit price
         */
        public Sale(String region, String product, int quantity, double price) {
            this.region = region;
            this.product = product;
            this.quantity = quantity;
            this.price = price;
        }

        /** @return the region */
        public String getRegion() {
            return region;
        }

        /** @return the product */
        public String getProduct() {
            return product;
        }

        /** @return units sold */
        public int getQuantity() {
            return quantity;
        }

        /** @return quantity times unit price */
        public double getTotal() {
            return quantity * price;
        }
    }

    /**
     * Sample data used by the demo and the tests.
     *
     * @return six sales across three regions
     */
    public static List<Sale> sampleSales() {
        return Arrays.asList(
                new Sale("north", "pen", 10, 1.5),
                new Sale("south", "pen", 4, 1.5),
                new Sale("north", "book", 2, 12.0),
                new Sale("east", "lamp", 1, 30.0),
                new Sale("south", "book", 3, 12.0),
                new Sale("north", "lamp", 2, 30.0));
    }

    /**
     * groupingBy with a sorted map factory and a counting downstream.
     *
     * @param sales the sales
     * @return number of sales per region, sorted by region
     */
    public static Map<String, Long> countByRegion(List<Sale> sales) {
        return sales.stream().collect(Collectors.groupingBy(Sale::getRegion, TreeMap::new, Collectors.counting()));
    }

    /**
     * groupingBy with mapping into a sorted set: "which products did each region sell?".
     *
     * @param sales the sales
     * @return products per region
     */
    public static Map<String, Set<String>> productsByRegion(List<Sale> sales) {
        return sales.stream().collect(Collectors.groupingBy(Sale::getRegion, TreeMap::new,
                Collectors.mapping(Sale::getProduct, Collectors.toCollection(TreeSet::new))));
    }

    /**
     * groupingBy with a summing downstream.
     *
     * @param sales the sales
     * @return revenue per product
     */
    public static Map<String, Double> revenueByProduct(List<Sale> sales) {
        return sales.stream().collect(Collectors.groupingBy(Sale::getProduct, TreeMap::new,
                Collectors.summingDouble(Sale::getTotal)));
    }

    /**
     * partitioningBy always produces both keys, even when one side is empty.
     *
     * @param sales the sales
     * @param threshold revenue threshold
     * @return products of sales above (true) and not above (false) the threshold
     */
    public static Map<Boolean, List<String>> partitionByRevenue(List<Sale> sales, double threshold) {
        return sales.stream().collect(Collectors.partitioningBy(s -> s.getTotal() > threshold,
                Collectors.mapping(Sale::getProduct, Collectors.toList())));
    }

    /**
     * joining with delimiter, prefix and suffix.
     *
     * @param sales the sales
     * @return the distinct products, sorted, like "{book | lamp | pen}"
     */
    public static String productList(List<Sale> sales) {
        return sales.stream().map(Sale::getProduct).distinct().sorted()
                .collect(Collectors.joining(" | ", "{", "}"));
    }

    /**
     * toMap with a merge function to resolve duplicate keys (here: add quantities).
     *
     * @param sales the sales
     * @return total quantity per product, sorted
     */
    public static Map<String, Integer> quantityByProduct(List<Sale> sales) {
        return sales.stream().collect(Collectors.toMap(Sale::getProduct, Sale::getQuantity,
                Integer::sum, TreeMap::new));
    }

    /**
     * toMap WITHOUT a merge function: fails as soon as two elements share a key.
     *
     * @param sales the sales
     * @return a product-to-quantity map; throws {@link IllegalStateException} on duplicate products
     */
    public static Map<String, Integer> quantityByProductNoMerge(List<Sale> sales) {
        return sales.stream().collect(Collectors.toMap(Sale::getProduct, Sale::getQuantity));
    }

    /**
     * collectingAndThen post-processes a collector's result, here to make the list read-only.
     *
     * @param sales the sales
     * @return an unmodifiable list of the regions, sorted, without duplicates
     */
    public static List<String> unmodifiableRegions(List<Sale> sales) {
        return sales.stream().map(Sale::getRegion).distinct().sorted()
                .collect(Collectors.collectingAndThen(Collectors.toList(), Collections::unmodifiableList));
    }

    /**
     * Summary statistics in one pass via a collector.
     *
     * @param sales the sales
     * @return statistics over each sale's total
     */
    public static DoubleSummaryStatistics revenueStats(List<Sale> sales) {
        return sales.stream().collect(Collectors.summarizingDouble(Sale::getTotal));
    }

    /**
     * Multi-level grouping: region, then product, summing quantity.
     *
     * @param sales the sales
     * @return nested sorted maps
     */
    public static Map<String, Map<String, Integer>> quantityByRegionAndProduct(List<Sale> sales) {
        return sales.stream().collect(Collectors.groupingBy(Sale::getRegion, TreeMap::new,
                Collectors.groupingBy(Sale::getProduct, TreeMap::new, Collectors.summingInt(Sale::getQuantity))));
    }

    /**
     * Index a list by a unique key using Function.identity() as the value mapper.
     *
     * @param words unique words
     * @return word length to word, sorted by length; throws on two words of equal length
     */
    public static Map<Integer, String> indexByLength(List<String> words) {
        return words.stream().collect(Collectors.toMap(String::length, Function.identity(),
                (a, b) -> {
                    throw new IllegalStateException("two words of length " + a.length() + ": " + a + ", " + b);
                }, TreeMap::new));
    }

    /** Prints the walkthrough; deterministic, so the regression suite can compare it with a golden file. */
    public static void demo(PrintStream out) {
        out.println("== Collectors (JEP 107, Standard in Java 8) ==");
        List<Sale> sales = sampleSales();
        out.println("countByRegion:      " + countByRegion(sales));
        out.println("productsByRegion:   " + productsByRegion(sales));
        out.println("revenueByProduct:   " + revenueByProduct(sales));
        out.println("partition > 20.0:   " + partitionByRevenue(sales, 20.0));
        out.println("joining:            " + productList(sales));
        out.println("toMap with merge:   " + quantityByProduct(sales));
        try {
            quantityByProductNoMerge(sales);
        } catch (IllegalStateException e) {
            out.println("toMap without merge: IllegalStateException (duplicate key)");
        }
        out.println("collectingAndThen:  " + unmodifiableRegions(sales));
        DoubleSummaryStatistics st = revenueStats(sales);
        out.println("revenue stats:      count=" + st.getCount() + " sum=" + st.getSum()
                + " min=" + st.getMin() + " max=" + st.getMax());
        out.println("two-level grouping: " + quantityByRegionAndProduct(sales));
        out.println("indexByLength:      " + indexByLength(Arrays.asList("a", "bb", "ccc")));
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
