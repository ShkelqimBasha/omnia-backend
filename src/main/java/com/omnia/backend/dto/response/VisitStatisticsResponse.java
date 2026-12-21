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
        long orders,
        List<Day> daily,
        List<Page> topPages,
        List<ProductViews> topProducts,
        List<Source> sources
) {
    public record Day(LocalDate date, long visitors, long views) { }

    public record Page(String path, long visitors, long views) { }

    public record ProductViews(long productId, String name, String shop, long visitors, long views) { }

    public record Source(String source, long visitors) { }
}
