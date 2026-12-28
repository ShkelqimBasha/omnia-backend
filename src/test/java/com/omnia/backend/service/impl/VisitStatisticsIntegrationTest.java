package com.omnia.backend.service.impl;

import com.omnia.backend.dto.request.PageViewRequest;
import com.omnia.backend.dto.response.VisitStatisticsResponse;
import com.omnia.backend.entity.Category;
import com.omnia.backend.entity.Organization;
import com.omnia.backend.entity.Order;
import com.omnia.backend.entity.Product;
import com.omnia.backend.entity.Role;
import com.omnia.backend.entity.User;
import com.omnia.backend.enums.CategoryStatus;
import com.omnia.backend.enums.OrganizationStatus;
import com.omnia.backend.enums.OrderStatus;
import com.omnia.backend.enums.ProductStatus;
import com.omnia.backend.enums.UserStatus;
import com.omnia.backend.integration.AbstractIntegrationTest;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Transactional
class VisitStatisticsIntegrationTest extends AbstractIntegrationTest {
    private static final String A = "a".repeat(40), B = "b".repeat(40);
    @Autowired VisitService visits;
    @Autowired JdbcTemplate jdbc;
    @Autowired EntityManager em;
    @Autowired org.springframework.test.web.servlet.MockMvc mvc;

    @Test void countsVisitorsViewsPagesProductsAndSources() {
        jdbc.update("DELETE FROM page_views");
        Organization shop = Organization.builder().name("Dyqani i vizitave").slug("vz-" + UUID.randomUUID()).status(OrganizationStatus.ACTIVE).build();
        em.persist(shop);
        Category category = Category.builder().name("Vizita " + UUID.randomUUID()).status(CategoryStatus.ACTIVE).build();
        em.persist(category);
        Product product = Product.builder().organization(shop).category(category).name("Atlete prove").price(BigDecimal.TEN).stock(1).status(ProductStatus.ACTIVE).build();
        em.persist(product);
        em.flush();
        String page = "/produkt/" + product.getId();

        assertTrue(visits.record(new PageViewRequest("/", "TIKTOK", A)));
        assertTrue(visits.record(new PageViewRequest(page, "INTERNAL", A)));
        assertTrue(visits.record(new PageViewRequest(page, "INSTAGRAM", B)));
        assertFalse(visits.record(new PageViewRequest("/paneli/admin", "DIRECT", B)));

        VisitStatisticsResponse s = visits.statistics(7);

        assertEquals(7, s.daily().size());
        assertNotNull(s.since());
        assertEquals(2, s.visitorsToday());
        assertEquals(3, s.viewsToday());
        assertEquals(2, s.visitors());
        assertEquals(3, s.views());
        assertEquals(2, s.daily().get(6).visitors());
        assertEquals(0, s.daily().get(0).views());

        // Products have their own list.
        assertEquals(1, s.topPages().size());
        assertEquals("/", s.topPages().get(0).path());
        assertEquals(1, s.topPages().get(0).views());

        assertEquals(1, s.topProducts().size());
        assertEquals("Atlete prove", s.topProducts().get(0).name());
        assertEquals("Dyqani i vizitave", s.topProducts().get(0).shop());
        assertEquals(2, s.topProducts().get(0).views());

        assertEquals(2, s.sources().size());
        assertTrue(s.sources().stream().anyMatch(x -> x.source().equals("TIKTOK") && x.visitors() == 1));
        assertTrue(s.sources().stream().anyMatch(x -> x.source().equals("INSTAGRAM") && x.visitors() == 1));

        // Nothing that identifies a person is stored: only the day's hash.
        assertEquals(0, jdbc.queryForObject(
                "SELECT COUNT(*) FROM page_views WHERE visitor_hash IN (?,?)", Integer.class, A, B));
        // At most the current day's salt (it is cached, so another test's rollback can leave none).
        assertTrue(jdbc.queryForObject("SELECT COUNT(*) FROM visit_salts", Integer.class) <= 1);
    }

    @Test void contactTapsAreListedApartAndAreNotPageViews() {
        jdbc.update("DELETE FROM page_views");
        assertTrue(visits.record(new PageViewRequest("/shitesi/7", "INSTAGRAM", A)));
        assertTrue(visits.record(new PageViewRequest("/klikim/whatsapp/shitesi/7", "INTERNAL", A)));
        assertTrue(visits.record(new PageViewRequest("/klikim/whatsapp/shitesi/7", "INTERNAL", B)));
        assertTrue(visits.record(new PageViewRequest("/klikim/telefon/produkt/208", "INTERNAL", A)));

        VisitStatisticsResponse s = visits.statistics(7);

        assertEquals(1, s.views());
        assertEquals(1, s.visitors());
        assertEquals(1, s.topPages().size());
        assertEquals("/shitesi/7", s.topPages().get(0).path());
        assertTrue(s.topProducts().isEmpty());

        assertEquals(2, s.contacts().size());
        assertEquals("/klikim/whatsapp/shitesi/7", s.contacts().get(0).path());
        assertEquals(2, s.contacts().get(0).views());
        assertEquals(2, s.contacts().get(0).visitors());
        assertEquals("/klikim/telefon/produkt/208", s.contacts().get(1).path());
        assertEquals(1, s.contacts().get(1).views());
    }

    @Test void conversionCountsBuyersSinceTheFirstVisitWithoutAdmins() {
        jdbc.update("DELETE FROM page_views");
        assertEquals(0, visits.statistics(30).orders());
        assertNull(visits.statistics(30).since());

        assertTrue(visits.record(new PageViewRequest("/", "DIRECT", A)));
        VisitStatisticsResponse before = visits.statistics(30);
        User buyer = user("USER"), admin = user("SUPER_ADMIN");
        Organization shop = Organization.builder().name("Dyqan").slug("vo-" + UUID.randomUUID()).status(OrganizationStatus.ACTIVE).build();
        em.persist(shop);
        java.time.LocalDateTime now = java.time.LocalDateTime.now(java.time.ZoneOffset.UTC).plusSeconds(2);
        order(buyer, shop, now);
        order(buyer, shop, now);
        order(admin, shop, now);
        order(buyer, shop, now.minusDays(3));

        VisitStatisticsResponse after = visits.statistics(30);
        assertEquals(2, after.orders() - before.orders());
        assertEquals(1, after.buyers() - before.buyers());
    }

    private User user(String roleName) {
        var roles = em.createQuery("select r from Role r where r.name=:n", Role.class).setParameter("n", roleName).getResultList();
        Role role = roles.isEmpty() ? Role.builder().name(roleName).build() : roles.get(0);
        if (roles.isEmpty()) em.persist(role);
        String id = "vz" + UUID.randomUUID().toString().replace("-", "");
        User u = User.builder().role(role).username(id).email(id + "@example.test").firstName("V").passwordHash("unused").emailVerified(true).status(UserStatus.ACTIVE).build();
        em.persist(u);
        return u;
    }

    private void order(User user, Organization shop, java.time.LocalDateTime createdAt) {
        Order o = Order.builder().user(user).organization(shop).organizationName(shop.getName()).totalAmount(BigDecimal.TEN).status(OrderStatus.PENDING).build();
        em.persist(o);
        em.flush();
        jdbc.update("UPDATE orders SET created_at=? WHERE id=?", createdAt, o.getId());
    }

    @Test void recordingIsPublicAndReadingIsNot() throws Exception {
        mvc.perform(post("/api/visits").contentType(MediaType.APPLICATION_JSON)
                .content("{\"path\":\"/produkte\",\"source\":\"DIRECT\",\"visitor\":\"" + A + "\"}"))
                .andExpect(status().isNoContent());
        mvc.perform(post("/api/visits").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/admin/visits")).andExpect(status().isUnauthorized());
    }
}
