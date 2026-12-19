package com.omnia.backend.service.impl;

import com.omnia.backend.entity.Product;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.mockito.Mockito.*;

/** The stock notice is for "nothing left", not for "running low". */
class OutOfStockNoticeTest {
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final EntityManager em = mock(EntityManager.class);
    private final NotificationWriter writer = new NotificationWriter(jdbc, em);

    private Product product(Integer stock) {
        return Product.builder().id(5L).name("Atlete").stock(stock).build();
    }

    @Test void lowButNotEmptyStockWritesNothing() {
        for (Integer stock : new Integer[]{1, 2, 4, 5, 20, null}) writer.low(product(stock), "edit");
        verifyNoInteractions(jdbc, em);
    }

    @Test void emptyStockLooksForItsRecipients() {
        writer.low(product(0), "order:9");
        verify(em).flush();
        verify(jdbc).queryForList(anyString(), eq(Long.class), any(), any());
    }
}
