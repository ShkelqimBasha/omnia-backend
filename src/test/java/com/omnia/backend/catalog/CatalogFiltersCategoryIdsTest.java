package com.omnia.backend.catalog;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.LongStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CatalogFiltersCategoryIdsTest {

    @Test
    void parsesDistinctPositiveIdsInOrder() {
        assertEquals(List.of(4L, 1L, 7L), CatalogFilters.categoryIds(" 4, 1,,7,4 "));
    }

    @Test
    void blankMeansNoFilter() {
        assertEquals(List.of(), CatalogFilters.categoryIds(null));
        assertEquals(List.of(), CatalogFilters.categoryIds("  "));
        assertTrue(CatalogFilters.fromQuery(Map.of("categoryIds", "")).isEmpty());
    }

    @Test
    void rejectsBadValuesAndTooMany() {
        assertThrows(IllegalArgumentException.class, () -> CatalogFilters.categoryIds("a,b"));
        assertThrows(IllegalArgumentException.class, () -> CatalogFilters.categoryIds("0"));
        String many = LongStream.rangeClosed(1, CatalogFilters.MAX_CATEGORY_IDS + 1)
                .mapToObj(Long::toString).collect(Collectors.joining(","));
        assertThrows(IllegalArgumentException.class, () -> CatalogFilters.categoryIds(many));
    }
}
