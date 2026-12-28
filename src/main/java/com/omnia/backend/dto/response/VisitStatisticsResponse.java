package com.omnia.backend.dto.response;

import java.time.LocalDate;
import java.util.List;

/** Visits of the public web pages for the admin overview. Days are Europe/Tirane calendar days. */
public record VisitStatisticsResponse(
        int days,
        /* First day with a recorded visit; null while nothing has been recorded. */
        LocalDate since,
        long visitorsToday,
        long viewsToday,
        /* A visitor is counted once per day: the same person on two days counts twice. */
        long visitors,
        long views,
        /* Orders since the first recorded visit in the period, admins' own left out. */
        long orders,
        /* Who placed them, once per day like visitors (an order split by shop is one buyer). */
        long buyers,
        List<Day> daily,
        /* Pages other than products, which have their own list. */
        List<Page> topPages,
        List<ProductViews> topProducts,
        List<Source> sources,
        /* Taps on "Telefono" / "WhatsApp" (paths under /klikim/), most tapped first; not part of views. */
        List<Page> contacts
) {
    public record Day(LocalDate date, long visitors, long views) { }

    public record Page(String path, long visitors, long views) { }

    public record ProductViews(long productId, String name, String shop, long visitors, long views) { }

    public record Source(String source, long visitors) { }
}
