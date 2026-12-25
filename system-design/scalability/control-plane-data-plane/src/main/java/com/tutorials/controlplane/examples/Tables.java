package com.tutorials.controlplane.examples;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;

/**
 * Turns the results of the examples and of the simulation into the tables of the README. A
 * regression test looks for each line of them there, so the page cannot show old numbers.
 *
 * @author Animesh Kumar Dubey
 */
public final class Tables {

    /** One line of a result. */
    private record Row(Map<?, ?> values) {
        private Object get(String name) {
            Object v = values.get(name);
            if (v == null) {
                throw new IllegalArgumentException("no " + name + " in " + values.keySet());
            }
            return v;
        }

        /** A text as it is, a whole number with commas, a fraction without needless zeros. */
        private String text(String name) {
            return get(name) instanceof Number n ? Tables.number(n.doubleValue()) : get(name).toString();
        }

        private double number(String name) {
            return ((Number) get(name)).doubleValue();
        }

        private boolean is(String name) {
            return get(name).equals(true);
        }
    }

    /** A column: its title and how to fill it. */
    private record Column(String title, Function<Row, String> cell) {
    }

    private Tables() {
    }

    private static String number(double v) {
        return String.format(Locale.ROOT, v == Math.rint(v) ? "%,.0f" : Math.abs(v * 10 - Math.rint(v * 10)) < 1e-9
                ? "%,.1f" : "%,.2f", v);
    }

    private static Column col(String title, String name) {
        return new Column(title, r -> r.text(name));
    }

    private static Column col(String title, Function<Row, String> cell) {
        return new Column(title, cell);
    }

    private static List<Row> rows(Map<?, ?> result, String name) {
        return ((List<?>) result.get(name)).stream().map(r -> new Row((Map<?, ?>) r)).toList();
    }

    private static List<String> table(List<Row> rows, Column... columns) {
        List<String> out = new ArrayList<>();
        out.add("| " + String.join(" | ", Arrays.stream(columns).map(Column::title).toList()) + " |");
        out.add("|" + "---|".repeat(columns.length));
        for (Row r : rows) {
            out.add("| " + String.join(" | ", Arrays.stream(columns).map(c -> c.cell().apply(r)).toList()) + " |");
        }
        out.add("");
        return out;
    }

    /** Numbers of two results side by side: one line per value, one column per result. */
    private static List<String> turned(List<Row> rows, String head, String... titlesAndNames) {
        List<String> out = new ArrayList<>();
        out.add("|  | " + String.join(" | ", rows.stream().map(r -> r.text(head)).toList()) + " |");
        out.add("|---|" + "---|".repeat(rows.size()));
        for (int i = 0; i < titlesAndNames.length; i += 2) {
            String name = titlesAndNames[i + 1];
            out.add("| " + titlesAndNames[i] + " | " + String.join(" | ", rows.stream().map(r -> r.text(name))
                    .toList()) + " |");
        }
        out.add("");
        return out;
    }

    /**
     * The tables of a result.
     *
     * @param name   name of its golden file
     * @param result the result
     * @return lines of Markdown
     */
    public static List<String> of(String name, Map<?, ?> result) {
        List<String> out = new ArrayList<>();
        switch (name) {
            case "one_change" -> oneChange(out, result);
            case "control_plane_down" -> down(out, result);
            case "cold_start" -> coldStart(out, result);
            case "constant_work" -> constantWork(out, result);
            case "bad_files" -> badFiles(out, result);
            case "wrong_but_valid" -> wrongButValid(out, result);
            case "what_waits" -> whatWaits(out, result);
            case "capacity" -> capacity(out, result);
            case "day" -> day(out, result);
            default -> throw new IllegalArgumentException("no tables for " + name);
        }
        return out;
    }

    private static void oneChange(List<String> out, Map<?, ?> result) {
        out.addAll(table(rows(result, "change"), col("Time", r -> r.text("at_s") + " s"), col("Who", "who"),
                col("Does what", "what"), col("Result", r -> r.text("result").startsWith("{")
                        ? "`" + r.text("result") + "`" : r.text("result")),
                col("First group", r -> "version " + r.text("first_group_version") + ", " + r.text("first_group")),
                col("Other servers", r -> "version " + r.text("others_version") + ", " + r.text("others"))));
        out.addAll(table(rows(result, "requests").stream().filter(r -> r.number("status") > 0).toList(),
                col("A request", "what"), col("Status", "status"), col("Answer from, or reason", "answer"),
                col("What the backend saw", "backend_saw")));
        out.addAll(table(rows(result, "refused_by_the_admin_gateway").stream().filter(r -> r.number("status") > 0)
                .toList(), col("Who", "who"), col("Tries", "what"), col("Status", "status"), col("Reason", "reason"),
                col("Message", "error")));
    }

    private static void down(List<String> out, Map<?, ?> result) {
        out.addAll(table(rows(result, "rows"), col("Design", "way"), col("Servers restarted in minute 30",
                        r -> r.is("all_servers_restarted") ? "yes" : "no"), col("Requests", "requests"),
                col("Failed", "failed"), col("Failed per 10 minutes, in %: before, six times during, after",
                        r -> String.join(", ", ((List<?>) r.get("failed_pct_per_10_minutes")).stream()
                                .map(v -> number(((Number) v).doubleValue())).toList())),
                col("Questions to the control plane", "questions_to_the_control_plane")));
    }

    private static String age(double minutes) {
        return minutes < 120 ? number(minutes) + " minutes" : number(Math.round(minutes / 144) / 10.0) + " days";
    }

    private static void coldStart(List<String> out, Map<?, ?> result) {
        out.addAll(table(rows(result, "starts"), col("Copy on disk", "disk"), col("Object store", "store"),
                col("In the release image", "image"),
                col("Serves", r -> r.is("ready") ? "version " + r.text("version") + " from " + r.text("from")
                        : "nothing, not ready"),
                col("Written", r -> r.is("ready") ? age(r.number("age_minutes")) + " ago" : ""),
                col("Ready after", r -> r.is("ready") ? r.text("start_took_ms") + " ms" : ""),
                col("A request gets", "status_of_a_request")));
        out.addAll(table(rows(result, "fleet"), col("200 servers start at once, object store", "store"),
                col("New servers", "new_servers"), col("Damaged disks", "damaged_disks"), col("From disk",
                        "from_disk"), col("From the store", "from_store"), col("From the image", "from_image"),
                col("Failed requests", "failed_requests"), col("Slowest start", r -> r.text("slowest_start_ms")
                        + " ms")));
    }

    private static void constantWork(List<String> out, Map<?, ?> result) {
        out.addAll(table(rows(result, "minutes"), col("Design", "design"), col("One minute", "when"),
                col("Entries that the control plane handles", "entries_of_the_control_plane"),
                col("Its work, at 100,000 entries/s", r -> r.text("seconds_of_work_for_the_control_plane") + " s"),
                col("Sent to 200 servers", r -> r.number("bytes_to_the_servers") < 1e6
                        ? number(Math.round(r.number("bytes_to_the_servers") / 100) / 10.0) + " KB"
                        : number(Math.round(r.number("bytes_to_the_servers") / 1e6)) + " MB"),
                col("by the", "sent_by"), col("Entries per server", "entries_per_server"),
                col("CPU units: control plane", "cpu_units_control_plane"),
                col("CPU units: one server", "cpu_units_per_server")));
        out.addAll(table(rows(result, "lost"), col("Design", "design"), col("Messages or files", "messages"),
                col("Lost", "lost"), col("Servers with wrong settings after the storm",
                        "servers_wrong_after_the_storm"), col("An hour later", "servers_wrong_an_hour_later"),
                col("Full copies on request", "full_copies_on_request")));
        out.addAll(table(rows(result, "sizes"), col("Room for customers", "customers"), col("File",
                        r -> number(Math.round(r.number("file_bytes") / 1e5) / 10.0) + " MB"),
                col("Per server", r -> r.text("mbit_per_second_per_server") + " Mbit/s"),
                col("Share of a 1 Gbit/s link", r -> r.text("share_of_a_1_gbit_link_pct") + "%"),
                col("200 servers", r -> r.text("gbit_per_second_for_200_servers") + " Gbit/s"),
                col("Written to each disk", r -> r.text("gigabytes_a_day_to_each_disk") + " GB a day")));
    }

    private static void badFiles(List<String> out, Map<?, ?> result) {
        out.addAll(table(rows(result, "files"), col("File", "file"), col("Refused by", "refused_by"),
                col("Message", "says"), col("Without this check", "without_this_check"),
                col("Without any check", "without_any_check")));
        out.addAll(table(rows(result, "publisher_dies").stream().filter(r -> r.text("group").equals("rest")
                        && !r.text("dies_after").equals("old files are removed")
                        || r.text("dies_after").equals("the lease is checked")).toList(),
                col("The publisher dies after this step", "dies_after"),
                col("Running servers then have", r -> "version " + r.text("servers_then_have")),
                col("A new server gets", r -> "version " + r.text("new_server_has")),
                col("After the next publisher", r -> "version " + r.text("servers_later_have"))));
        out.addAll(table(rows(result, "two_publishers"), col("The pointer is", "pointer"),
                col("The sleeper's round ends", "sleeper_ends_with"),
                col("A running server had", r -> "version " + r.text("running_server_had")),
                col("Its next round", "its_next_round"), col("and it has", r -> "version "
                        + r.text("running_server_has")),
                col("A new server gets", r -> "version " + r.text("new_server_has"))));
    }

    private static void wrongButValid(List<String> out, Map<?, ?> result) {
        out.addAll(table(rows(result, "rows"), col("Change", "change"), col("How", "how"),
                col("Requests", "requests"), col("Failed", "failed"), col("Share", r -> r.text("failed_pct") + "%"),
                col("Servers hit", "servers_hit"),
                col("On all servers after", r -> r.number("everywhere_after_s") == 0 ? "never"
                        : r.text("everywhere_after_s") + " s"),
                col("Old settings back after", r -> r.number("back_after_s") == 0 ? ""
                        : r.text("back_after_s") + " s")));
    }

    private static void whatWaits(List<String> out, Map<?, ?> result) {
        out.addAll(table(rows(result, "waits"), col("Wanted in minute 10 of the outage", "what"),
                col("Works after", r -> r.text("works_after_minutes") + " minutes"),
                col("Failed requests of everybody else", "failed_requests_of_others")));
        out.addAll(table(rows(result, "revoked_key"), col("Remedy", "remedy"),
                col("The leaked key still works for", r -> r.text("leaked_key_works_for_minutes") + " minutes"),
                col("Good customers are locked out for", r -> r.text("good_customers_out_for_minutes") + " minutes"),
                col("Their refused requests", r -> r.text("refused_requests_of_good_customers_pct") + "%"),
                col("Renewals a day, 10,000 customers", "renewals_a_day_for_10000_customers")));
    }

    private static void capacity(List<String> out, Map<?, ?> result) {
        out.addAll(turned(rows(result, "plans"), "level", "Customers", "customers", "Peak requests/s",
                "peak_requests_per_second", "Data servers", "servers", "Settings file, MB", "file_megabytes",
                "Per server, Mbit/s", "mbit_per_second_per_server", "From the object store, Gbit/s",
                "gbit_per_second_from_the_store", "The same in cells of size 1x, Gbit/s",
                "gbit_per_second_in_cells_of_1x", "Publisher writes, MB/s", "publisher_megabytes_per_second",
                "Relays at 3 Gbit/s each", "relays"));
    }

    private static void day(List<String> out, Map<?, ?> result) {
        List<Row> rows = rows(result, "rows");
        out.addAll(table(rows, col("Design", "way"), col("Requests failed", "failed"),
                col("in the outage", "failed_in_the_outage"), col("by the broken entry", "failed_by_the_bad_entry"),
                col("p50", r -> r.text("p50_ms") + " ms"), col("p95", r -> r.text("p95_ms") + " ms"),
                col("p99", r -> r.text("p99_ms") + " ms"),
                col("Oldest news behind an answer", r -> r.text("oldest_news_served_minutes") + " min")));
        out.addAll(table(rows, col("Design", "way"), col("Work of the control plane, entries/s, mean",
                        "control_plane_entries_per_second_mean"),
                col("busiest second", "control_plane_entries_asked_for_in_the_busiest_second"),
                col("Longest queue", r -> r.text("longest_queue_s") + " s"),
                col("Sent to the servers", r -> r.text("gigabytes_to_the_servers") + " GB"),
                col("A change is everywhere after, median", r -> r.text("change_everywhere_after_s_median") + " s"),
                col("worst in the storm", r -> r.text("change_everywhere_after_s_worst_in_the_storm") + " s"),
                col("worst while the broken entry is there",
                        r -> r.text("change_everywhere_after_s_worst_with_the_bad_entry") + " s"),
                col("worst of all", r -> r.text("change_everywhere_after_s_worst") + " s")));
    }
}
