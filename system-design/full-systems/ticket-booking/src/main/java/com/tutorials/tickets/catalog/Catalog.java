// Author: Animesh Kumar Dubey
package com.tutorials.tickets.catalog;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;

/**
 * The catalogue: cities, venues, screens with their seat maps, and shows. It is read-mostly
 * (it changes when a cinema schedules next week, not during a sale), so it is cached
 * everywhere and partitioned by city.
 *
 * <p>Tables in a real deployment ({@code K} marks the primary key, {@code I} an index):
 * <pre>
 * cities      (city_id K, name, region)
 * venues      (venue_id K, city_id I, name)
 * screens     (screen_id K, venue_id I, name)
 * seat_layout (screen_id K, seat_id K, row, block, pos, category, price_minor)
 * shows       (show_id K, event_id I(event_id, city_id), city_id I(city_id, starts_at),
 *              venue_id, screen_id, starts_at, hot)
 * </pre>
 *
 * @author Animesh Kumar Dubey
 */
public final class Catalog {

    /** Start of the demo schedule: 2027-01-15 00:00 UTC. */
    public static final long DAY0 = 1_799_971_200L;

    private final Map<String, City> cities = new LinkedHashMap<>();
    private final Map<String, Venue> venues = new LinkedHashMap<>();
    private final Map<String, Screen> screens = new LinkedHashMap<>();
    private final Map<String, Show> shows = new LinkedHashMap<>();

    /** @param c a city to add */
    public void add(City c) {
        cities.put(c.id(), c);
    }

    /** @param v a venue to add (its city must exist) */
    public void add(Venue v) {
        require(cities, v.cityId(), "city");
        venues.put(v.id(), v);
    }

    /** @param s a screen to add (its venue must exist) */
    public void add(Screen s) {
        require(venues, s.venueId(), "venue");
        screens.put(s.id(), s);
    }

    /** @param s a show to add (its screen must exist and belong to the given venue and city) */
    public void add(Show s) {
        Screen screen = require(screens, s.screenId(), "screen");
        Venue venue = require(venues, s.venueId(), "venue");
        if (!screen.venueId().equals(venue.id()) || !venue.cityId().equals(s.cityId())) {
            throw new IllegalArgumentException("show " + s.id() + " does not match its screen's venue and city");
        }
        shows.put(s.id(), s);
    }

    private static <T> T require(Map<String, T> m, String id, String what) {
        T v = m.get(id);
        if (v == null) {
            throw new NoSuchElementException("no " + what + " " + id);
        }
        return v;
    }

    /** @return cities in insertion order */
    public List<City> cities() {
        return List.copyOf(cities.values());
    }

    /** @return venues in insertion order */
    public List<Venue> venues() {
        return List.copyOf(venues.values());
    }

    /** @return every show in insertion order */
    public List<Show> shows() {
        return List.copyOf(shows.values());
    }

    /**
     * @param id show id
     * @return the show, or null
     */
    public Show show(String id) {
        return shows.get(id);
    }

    /**
     * @param id screen id
     * @return the screen, or null
     */
    public Screen screen(String id) {
        return screens.get(id);
    }

    /**
     * @param id venue id
     * @return the venue, or null
     */
    public Venue venue(String id) {
        return venues.get(id);
    }

    /**
     * @param id city id
     * @return the city, or null
     */
    public City city(String id) {
        return cities.get(id);
    }

    /**
     * @param showId show id
     * @return the screen the show plays on
     * @throws NoSuchElementException if there is no such show
     */
    public Screen screenOf(String showId) {
        Show s = shows.get(showId);
        if (s == null) {
            throw new NoSuchElementException("no show " + showId);
        }
        return screens.get(s.screenId());
    }

    /**
     * The listing query, served from the index {@code (city_id, starts_at)}.
     *
     * @param cityId city
     * @return the city's shows by start time, then id
     */
    public List<Show> showsInCity(String cityId) {
        List<Show> out = new ArrayList<>();
        for (Show s : shows.values()) {
            if (s.cityId().equals(cityId)) {
                out.add(s);
            }
        }
        out.sort(Comparator.comparingLong(Show::startsAtEpochS).thenComparing(Show::id));
        return out;
    }

    /**
     * A cinema screen of 168 seats: rows A to D silver (front, 18 seats in blocks of 4, 10
     * and 4), E to H gold, J and K platinum recliners (12 seats in two blocks of 6).
     *
     * @param id      screen id
     * @param venueId venue id
     * @param name    display name
     * @return the screen
     */
    public static Screen cinemaScreen(String id, String venueId, String name) {
        List<RowDef> rows = new ArrayList<>();
        for (String r : new String[] {"A", "B", "C", "D"}) {
            rows.add(new RowDef(r, Category.SILVER, 18_000, 4, 10, 4));
        }
        for (String r : new String[] {"E", "F", "G", "H"}) {
            rows.add(new RowDef(r, Category.GOLD, 25_000, 4, 10, 4));
        }
        for (String r : new String[] {"J", "K"}) {
            rows.add(new RowDef(r, Category.PLATINUM, 45_000, 6, 6));
        }
        return new Screen(id, venueId, name, rows);
    }

    /**
     * An arena of {@code sections x rowsPerSection x seatsPerRow} seats. Each section row is
     * one block (aisles between sections). Sections 0 to 9 are platinum, the next 30% gold,
     * the rest silver. Row labels look like {@code S012-R03}, seats {@code S012-R03-17}.
     *
     * @param id             screen id
     * @param venueId        venue id
     * @param sections       sections, nearest the stage first
     * @param rowsPerSection rows per section
     * @param seatsPerRow    seats per row
     * @return the arena
     */
    public static Screen arena(String id, String venueId, int sections, int rowsPerSection, int seatsPerRow) {
        List<RowDef> rows = new ArrayList<>();
        for (int s = 0; s < sections; s++) {
            Category c = s < Math.max(1, sections / 10) ? Category.PLATINUM
                    : s < Math.max(2, sections * 4 / 10) ? Category.GOLD : Category.SILVER;
            long price = switch (c) {
                case PLATINUM -> 1_500_000;
                case GOLD -> 600_000;
                case SILVER -> 250_000;
            };
            for (int r = 0; r < rowsPerSection; r++) {
                rows.add(new RowDef(String.format("S%03d-R%02d", s + 1, r + 1), c, price, seatsPerRow));
            }
        }
        return new Screen(id, venueId, "Arena", rows);
    }

    /**
     * The demo catalogue: four cities, two cinemas per city with two screens each, three
     * shows per screen on 2027-01-15, and one stadium in Mumbai with a 50,000-seat concert
     * on sale ({@code shw-concert}, 100 sections x 20 rows x 25 seats, marked hot).
     *
     * @return the catalogue
     */
    public static Catalog demo() {
        Catalog c = new Catalog();
        String[][] cities = {{"MUM", "Mumbai", "west"}, {"DEL", "Delhi", "north"}, {"BLR", "Bengaluru", "south"},
            {"CHE", "Chennai", "south"}};
        String[] movies = {"Monsoon Express", "The Last Light"};
        int showNo = 0;
        for (String[] city : cities) {
            c.add(new City(city[0], city[1], city[2]));
            for (int v = 1; v <= 2; v++) {
                String venueId = "ven-" + city[0].toLowerCase() + "-" + v;
                c.add(new Venue(venueId, city[0], city[1] + " Cinema " + v));
                for (int a = 1; a <= 2; a++) {
                    String screenId = venueId + "-audi" + a;
                    c.add(cinemaScreen(screenId, venueId, "Audi " + a));
                    int[] hours = {10, 14, 19};
                    for (int h = 0; h < hours.length; h++) {
                        showNo++;
                        int movie = (a + h) % 2;
                        c.add(new Show("shw-" + city[0].toLowerCase() + "-" + showNo, "evt-movie-" + (movie + 1),
                                movies[movie], city[0], venueId, screenId, DAY0 + hours[h] * 3_600L, false));
                    }
                }
            }
        }
        c.add(new Venue("ven-mum-stadium", "MUM", "Mumbai Stadium"));
        c.add(arena("ven-mum-stadium-arena", "ven-mum-stadium", 100, 20, 25));
        c.add(new Show("shw-concert", "evt-concert-1", "Arena Tour 2027", "MUM", "ven-mum-stadium",
                "ven-mum-stadium-arena", DAY0 + 30 * 86_400L + 19 * 3_600L, true));
        return c;
    }
}
