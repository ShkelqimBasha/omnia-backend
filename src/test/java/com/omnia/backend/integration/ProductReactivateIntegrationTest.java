package com.omnia.backend.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.omnia.backend.entity.Category;
import com.omnia.backend.entity.Organization;
import com.omnia.backend.entity.OrganizationMember;
import com.omnia.backend.entity.User;
import com.omnia.backend.enums.CategoryKind;
import com.omnia.backend.enums.CategoryStatus;
import com.omnia.backend.enums.OrganizationMemberRole;
import com.omnia.backend.enums.OrganizationMemberStatus;
import com.omnia.backend.enums.OrganizationStatus;
import com.omnia.backend.repository.CategoryRepository;
import com.omnia.backend.repository.OrganizationMemberRepository;
import com.omnia.backend.repository.OrganizationRepository;
import com.omnia.backend.repository.RoleRepository;
import com.omnia.backend.repository.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * POST /api/products/{id}/reactivate on real MySQL: the undo of the soft delete, for platform
 * admins only. The soft delete only sets the status, so sizes, colours, photos and cart rows
 * are the same after a deactivate-reactivate round trip.
 * Not @Transactional: every request commits as in production.
 */
class ProductReactivateIntegrationTest extends AbstractIntegrationTest {

    private static final String SUPER = "reactivate-super@example.com";
    private static final String ADMIN = "reactivate-admin@example.com";
    private static final String OWNER = "reactivate-owner@example.com";
    private static final String BUYER = "reactivate-buyer@example.com";

    private static final String PINK_AND_BLACK =
            ",\"colors\":[{\"name\":\"Rozë\",\"hex\":\"#FDBEC2\"},{\"name\":\"E zezë\",\"hex\":\"#000000\"}]"
                    + ",\"sizes\":[{\"value\":\"L\",\"stock\":1,\"color\":\"E zezë\"},"
                    + "{\"value\":\"L\",\"stock\":2,\"color\":\"Rozë\"},{\"value\":\"M\",\"stock\":3,\"color\":\"Rozë\"}]";

    @Autowired private CategoryRepository categoryRepository;
    @Autowired private OrganizationRepository organizationRepository;
    @Autowired private OrganizationMemberRepository memberRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private JdbcTemplate jdbc;

    private Category clothing;
    private Organization seller;
    private final List<Long> products = new ArrayList<>();

    @BeforeEach
    void setUp() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        ensureUser(SUPER, "reactivate_super", "SUPER_ADMIN");
        ensureUser(ADMIN, "reactivate_admin", "ADMIN");
        User owner = ensureUser(OWNER, "reactivate_owner", "USER");
        ensureUser(BUYER, "reactivate_buyer", "USER");
        clearAdminLog();
        seller = organizationRepository.save(Organization.builder().name("Butiku " + suffix)
                .slug("butiku-" + suffix).status(OrganizationStatus.ACTIVE).build());
        memberRepository.save(OrganizationMember.builder().organization(seller).user(owner)
                .membershipRole(OrganizationMemberRole.OWNER).status(OrganizationMemberStatus.ACTIVE).build());
        clothing = categoryRepository.save(Category.builder().name("Veshje " + suffix)
                .status(CategoryStatus.ACTIVE).kind(CategoryKind.CLOTHING).build());
    }

    @AfterEach
    void tearDown() {
        jdbc.update("DELETE FROM cart_items WHERE cart_id IN (SELECT id FROM cart WHERE user_id = ?)", userId(BUYER));
        for (Long product : products) {
            jdbc.update("DELETE FROM products WHERE id = ?", product);
        }
        clearAdminLog();
        jdbc.update("DELETE FROM organization_members WHERE organization_id = ?", seller.getId());
        organizationRepository.deleteById(seller.getId());
        jdbc.update("DELETE FROM categories WHERE id = ?", clothing.getId());
    }

    private User ensureUser(String email, String username, String role) {
        return userRepository.findByEmail(email).orElseGet(() -> userRepository.saveAndFlush(User.builder()
                .firstName("Test").lastName(username).username(username).email(email).passwordHash("hash")
                .role(roleRepository.findByName(role).orElseThrow()).emailVerified(true).build()));
    }

    private long userId(String email) {
        return userRepository.findByEmail(email).orElseThrow().getId();
    }

    private void clearAdminLog() {
        jdbc.update("DELETE FROM admin_action_log WHERE actor_id IN (?, ?)", userId(SUPER), userId(ADMIN));
    }

    private ResultActions as(String email, MockHttpServletRequestBuilder request) throws Exception {
        String role = SUPER.equals(email) ? "SUPER_ADMIN" : ADMIN.equals(email) ? "ADMIN" : "USER";
        return mockMvc.perform(request.with(user(email).roles(role)));
    }

    private ResultActions json(String email, MockHttpServletRequestBuilder request, String body) throws Exception {
        return as(email, request.contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private JsonNode body(ResultActions result) throws Exception {
        return objectMapper.readTree(result.andReturn().getResponse().getContentAsString());
    }

    /** A dress of the shop with two colours and three (colour, size) rows; "extra" replaces them. */
    private long createProduct(String extra) throws Exception {
        JsonNode created = body(json(ADMIN, post("/api/products"),
                "{\"name\":\"Fustan veror\",\"price\":20.00,\"categoryId\":" + clothing.getId()
                        + ",\"organizationId\":" + seller.getId() + extra + "}")
                .andExpect(status().isCreated()));
        long id = created.get("id").asLong();
        products.add(id);
        return id;
    }

    private long deactivated(String extra) throws Exception {
        long id = createProduct(extra);
        as(ADMIN, delete("/api/products/{id}", id)).andExpect(status().isNoContent());
        assertEquals("INACTIVE", statusOf(id));
        return id;
    }

    private String statusOf(long productId) {
        return jdbc.queryForObject("SELECT status FROM products WHERE id = ?", String.class, productId);
    }

    private List<String> rows(long productId) {
        return jdbc.queryForList("SELECT CONCAT(id, ' ', color, '/', variant_value, ':', stock) FROM product_variants "
                + "WHERE product_id = ? ORDER BY color, variant_value", String.class, productId);
    }

    private List<String> colorRows(long productId) {
        return jdbc.queryForList("SELECT CONCAT(id, ' ', name, ' ', hex, ' ', COALESCE(image_id, 'null')) "
                + "FROM product_colors WHERE product_id = ? ORDER BY position", String.class, productId);
    }

    private List<String> imageRows(long productId) {
        return jdbc.queryForList("SELECT CONCAT(id, ' ', image_url) FROM product_images "
                + "WHERE product_id = ? ORDER BY id", String.class, productId);
    }

    private int logRows(String email, long productId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM admin_action_log WHERE actor_id = ? "
                        + "AND http_method = 'POST' AND route = '/api/products/{id}/reactivate' AND target_id = ?",
                Integer.class, userId(email), String.valueOf(productId));
    }

    @Test
    void adminReactivatesAndTheProductIsPublicAndBuyableAgainWithItsSizesColoursAndPhotos() throws Exception {
        long dress = createProduct(PINK_AND_BLACK);
        jdbc.update("INSERT INTO product_images (product_id, image_url, is_primary, sort_order) VALUES (?, ?, 1, 1)",
                dress, "https://img.example/fustan.jpg");
        JsonNode live = body(mockMvc.perform(get("/api/products/{id}", dress)).andExpect(status().isOk()));
        long pinkM = live.get("sizes").get(0).get("id").asLong();
        long pinkL = live.get("sizes").get(1).get("id").asLong();
        json(BUYER, post("/api/cart"), "{\"productId\":" + dress + ",\"variantId\":" + pinkL + ",\"quantity\":1}")
                .andExpect(status().isOk());
        List<String> rows = rows(dress);
        List<String> colours = colorRows(dress);
        List<String> images = imageRows(dress);
        assertEquals(3, rows.size());
        assertEquals(2, colours.size());
        assertEquals(1, images.size());
        String category = clothing.getId().toString();

        // The soft delete: gone for the public, cannot go in a cart; nothing but the status changed.
        as(ADMIN, delete("/api/products/{id}", dress)).andExpect(status().isNoContent());
        assertEquals("INACTIVE", statusOf(dress));
        mockMvc.perform(get("/api/products/{id}", dress)).andExpect(status().isNotFound());
        mockMvc.perform(get("/api/products").param("categoryId", category))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(0));
        json(BUYER, post("/api/cart"), "{\"productId\":" + dress + ",\"variantId\":" + pinkM + ",\"quantity\":1}")
                .andExpect(status().isBadRequest());
        assertEquals(rows, rows(dress));
        assertEquals(colours, colorRows(dress));
        assertEquals(images, imageRows(dress));

        // The answer is the product, as the update endpoint gives it.
        as(ADMIN, post("/api/products/{id}/reactivate", dress))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(dress))
                .andExpect(jsonPath("$.name").value("Fustan veror"))
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.organizationId").value(seller.getId()))
                .andExpect(jsonPath("$.stock").value(6))
                .andExpect(jsonPath("$.colors.length()").value(2))
                .andExpect(jsonPath("$.colors[0].name").value("Rozë"))
                .andExpect(jsonPath("$.sizes.length()").value(3))
                .andExpect(jsonPath("$.sizes[0].id").value(pinkM))
                .andExpect(jsonPath("$.sizes[0].stock").value(3))
                .andExpect(jsonPath("$.imageUrls[0]").value("https://img.example/fustan.jpg"))
                .andExpect(jsonPath("$.attributes.color").value("Rozë, E zezë"));
        assertEquals("ACTIVE", statusOf(dress));
        assertEquals(rows, rows(dress));
        assertEquals(colours, colorRows(dress));
        assertEquals(images, imageRows(dress));

        // Public again, by id and in the list, with the same payload as before the delete.
        JsonNode again = body(mockMvc.perform(get("/api/products/{id}", dress)).andExpect(status().isOk()));
        assertEquals(live.get("sizes"), again.get("sizes"));
        assertEquals(live.get("colors"), again.get("colors"));
        assertEquals(live.get("imageUrls"), again.get("imageUrls"));
        assertEquals(live.get("stock"), again.get("stock"));
        mockMvc.perform(get("/api/products").param("categoryId", category))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(1))
                .andExpect(jsonPath("$.content[0].id").value(dress))
                .andExpect(jsonPath("$.content[0].status").value("ACTIVE"));

        // Buyable again; the row the buyer had in the cart before the delete is still there.
        json(BUYER, post("/api/cart"), "{\"productId\":" + dress + ",\"variantId\":" + pinkM + ",\"quantity\":1}")
                .andExpect(status().isOk());
        as(BUYER, get("/api/cart"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.items[?(@.variantId == " + pinkL + ")].availableStock").value(2));

        // One admin action log row, like the one the delete writes for an admin.
        assertEquals(1, logRows(ADMIN, dress));
        assertEquals("Produkti: Fustan veror", jdbc.queryForObject(
                "SELECT detail FROM admin_action_log WHERE actor_id = ? AND route = '/api/products/{id}/reactivate'",
                String.class, userId(ADMIN)));
    }

    @Test
    void superAdminMayReactivateToo() throws Exception {
        long dress = deactivated(",\"sizes\":[{\"value\":\"M\",\"stock\":2}]");

        as(SUPER, post("/api/products/{id}/reactivate", dress))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACTIVE"));
        assertEquals("ACTIVE", statusOf(dress));
        assertEquals(1, logRows(SUPER, dress));
    }

    @Test
    void onlyAPlatformAdminMayReactivate() throws Exception {
        long dress = deactivated(",\"sizes\":[{\"value\":\"M\",\"stock\":2}]");

        // The shop's own owner sees the hidden product but cannot bring it back.
        as(OWNER, get("/api/products/{id}", dress)).andExpect(status().isOk());
        as(OWNER, post("/api/products/{id}/reactivate", dress)).andExpect(status().isForbidden());
        as(BUYER, post("/api/products/{id}/reactivate", dress)).andExpect(status().isForbidden());
        mockMvc.perform(post("/api/products/{id}/reactivate", dress)).andExpect(status().isUnauthorized());
        assertEquals("INACTIVE", statusOf(dress));
        mockMvc.perform(get("/api/products/{id}", dress)).andExpect(status().isNotFound());

        // Whether a product exists is not told to someone who may not reactivate.
        as(OWNER, post("/api/products/{id}/reactivate", 999_999_999L)).andExpect(status().isForbidden());
        mockMvc.perform(post("/api/products/{id}/reactivate", 999_999_999L)).andExpect(status().isUnauthorized());
    }

    @Test
    void unknownProductIsNotFound() throws Exception {
        as(ADMIN, post("/api/products/{id}/reactivate", 999_999_999L))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.message").value("Product not found"));
        assertEquals(0, logRows(ADMIN, 999_999_999L));
    }

    @Test
    void anActiveProductIsAnsweredUnchanged() throws Exception {
        long dress = createProduct(PINK_AND_BLACK);
        List<String> rows = rows(dress);
        List<String> colours = colorRows(dress);

        for (int i = 0; i < 2; i++) {
            as(ADMIN, post("/api/products/{id}/reactivate", dress))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.id").value(dress))
                    .andExpect(jsonPath("$.status").value("ACTIVE"))
                    .andExpect(jsonPath("$.stock").value(6))
                    .andExpect(jsonPath("$.sizes.length()").value(3));
        }
        assertEquals("ACTIVE", statusOf(dress));
        assertEquals(rows, rows(dress));
        assertEquals(colours, colorRows(dress));

        // Reactivating twice after a delete: the second call changes nothing either.
        as(ADMIN, delete("/api/products/{id}", dress)).andExpect(status().isNoContent());
        as(ADMIN, post("/api/products/{id}/reactivate", dress)).andExpect(status().isOk());
        as(ADMIN, post("/api/products/{id}/reactivate", dress))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACTIVE"));
        assertEquals("ACTIVE", statusOf(dress));
    }

    @Test
    void refusedWhileTheCompanyIsNotActive() throws Exception {
        long dress = deactivated(",\"sizes\":[{\"value\":\"M\",\"stock\":2}]");

        for (String companyStatus : List.of("SUSPENDED", "INACTIVE")) {
            jdbc.update("UPDATE organizations SET status = ? WHERE id = ?", companyStatus, seller.getId());
            as(ADMIN, post("/api/products/{id}/reactivate", dress))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.message")
                            .value("Produkti nuk mund të riaktivizohet: kompania e tij nuk është aktive"));
            assertEquals("INACTIVE", statusOf(dress));
        }
        assertEquals(0, logRows(ADMIN, dress));

        jdbc.update("UPDATE organizations SET status = 'ACTIVE' WHERE id = ?", seller.getId());
        as(ADMIN, post("/api/products/{id}/reactivate", dress)).andExpect(status().isOk());
        assertEquals("ACTIVE", statusOf(dress));
    }

    @Test
    void refusedWhileTheCategoryIsNotActive() throws Exception {
        long dress = deactivated(",\"sizes\":[{\"value\":\"M\",\"stock\":2}]");

        // What DELETE /api/categories/{id} does: the category stays, INACTIVE.
        jdbc.update("UPDATE categories SET status = 'INACTIVE' WHERE id = ?", clothing.getId());
        as(ADMIN, post("/api/products/{id}/reactivate", dress))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message")
                        .value("Produkti nuk mund të riaktivizohet: kategoria e tij nuk është aktive"));
        assertEquals("INACTIVE", statusOf(dress));

        jdbc.update("UPDATE categories SET status = 'ACTIVE' WHERE id = ?", clothing.getId());
        as(ADMIN, post("/api/products/{id}/reactivate", dress))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACTIVE"));
    }
}
