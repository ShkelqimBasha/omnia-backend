package com.omnia.backend.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.omnia.backend.entity.Category;
import com.omnia.backend.entity.Organization;
import com.omnia.backend.entity.Product;
import com.omnia.backend.entity.Role;
import com.omnia.backend.entity.UploadedFile;
import com.omnia.backend.entity.User;
import com.omnia.backend.enums.CategoryStatus;
import com.omnia.backend.enums.OrganizationStatus;
import com.omnia.backend.enums.ProductStatus;
import com.omnia.backend.repository.CategoryRepository;
import com.omnia.backend.repository.OrganizationRepository;
import com.omnia.backend.repository.ProductRepository;
import com.omnia.backend.repository.RoleRepository;
import com.omnia.backend.repository.UploadedFileRepository;
import com.omnia.backend.repository.UserRepository;
import com.omnia.backend.security.jwt.JwtService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.anonymous;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * "Ndiq dyqanin": follow and unfollow a shop, the public follower count, the list of followed
 * shops, and what account deletion does to follows.
 */
class ShopFollowIntegrationTest extends AbstractIntegrationTest {

    private static final String PASSWORD = "Secret123!";

    @Autowired private OrganizationRepository organizationRepository;
    @Autowired private ProductRepository productRepository;
    @Autowired private CategoryRepository categoryRepository;
    @Autowired private UploadedFileRepository uploadedFileRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private JwtService jwtService;
    @Autowired private JdbcTemplate jdbc;

    private final List<Long> userIds = new ArrayList<>();
    private final List<Long> organizationIds = new ArrayList<>();
    private final List<Long> fileIds = new ArrayList<>();

    private User buyer;
    private User other;
    private Category category;
    private Organization shop;

    @BeforeEach
    void setUp() {
        buyer = saveUser();
        other = saveUser();

        category = categoryRepository.saveAndFlush(
                Category.builder()
                        .name("Follow category " + suffix())
                        .description("Category used by shop follow tests")
                        .status(CategoryStatus.ACTIVE)
                        .build()
        );

        shop = saveShop("Dyqani", OrganizationStatus.ACTIVE);
    }

    @AfterEach
    void cleanUp() {
        for (Long organizationId : organizationIds) {
            jdbc.update("DELETE FROM seller_applications WHERE organization_id = ?", organizationId);
            jdbc.update("DELETE FROM products WHERE organization_id = ?", organizationId);
            jdbc.update("DELETE FROM organization_members WHERE organization_id = ?", organizationId);
            jdbc.update("DELETE FROM organizations WHERE id = ?", organizationId);
        }
        for (Long fileId : fileIds) {
            jdbc.update("DELETE FROM uploaded_files WHERE id = ?", fileId);
        }
        jdbc.update("DELETE FROM categories WHERE id = ?", category.getId());
        for (Long userId : userIds) {
            jdbc.update("DELETE FROM users WHERE id = ?", userId);
        }
    }

    // ------------------------------------------------------- follow / unfollow

    @Test
    void followAndUnfollow_ShouldBeIdempotentAndCountFollowers() throws Exception {

        follow(buyer, shop)
                .andExpect(jsonPath("$.following").value(true))
                .andExpect(jsonPath("$.followers").value(1));

        Object firstFollowedAt = followedAt(buyer, shop);

        // Following again changes nothing, not even the time of the follow.
        MvcResult again = follow(buyer, shop)
                .andExpect(jsonPath("$.following").value(true))
                .andExpect(jsonPath("$.followers").value(1))
                .andReturn();

        assertThat(body(again).size()).as("only following and followers").isEqualTo(2);
        assertThat(followedAt(buyer, shop)).isEqualTo(firstFollowedAt);
        assertThat(rows(shop)).isEqualTo(1);

        follow(other, shop)
                .andExpect(jsonPath("$.following").value(true))
                .andExpect(jsonPath("$.followers").value(2));

        unfollow(buyer, shop)
                .andExpect(jsonPath("$.following").value(false))
                .andExpect(jsonPath("$.followers").value(1));

        // Unfollowing a shop that is not followed is fine too.
        MvcResult twice = unfollow(buyer, shop)
                .andExpect(jsonPath("$.following").value(false))
                .andExpect(jsonPath("$.followers").value(1))
                .andReturn();

        assertThat(body(twice).size()).isEqualTo(2);
        assertThat(rows(shop)).isEqualTo(1);
    }

    @Test
    void follow_ByAMemberOfTheShop_ShouldWorkLikeForAnyBuyer() throws Exception {

        jdbc.update(
                "INSERT INTO organization_members(organization_id, user_id, membership_role, status) "
                        + "VALUES(?, ?, 'OWNER', 'ACTIVE')",
                shop.getId(),
                buyer.getId()
        );

        follow(buyer, shop)
                .andExpect(jsonPath("$.following").value(true))
                .andExpect(jsonPath("$.followers").value(1));
    }

    @Test
    void followAndUnfollow_WithoutSignIn_ShouldBeUnauthorized() throws Exception {

        mockMvc.perform(put("/api/organizations/{id}/follow", shop.getId()).with(anonymous()))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(delete("/api/organizations/{id}/follow", shop.getId()).with(anonymous()))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(get("/api/users/me/followed-shops").with(anonymous()))
                .andExpect(status().isUnauthorized());

        assertThat(rows(shop)).isZero();
    }

    @Test
    void follow_UnknownOrNonPublicShop_ShouldReturnNotFound() throws Exception {

        Organization inactive = saveShop("Mbyllur", OrganizationStatus.INACTIVE);
        Organization suspended = saveShop("Pezulluar", OrganizationStatus.SUSPENDED);

        mockMvc.perform(put("/api/organizations/{id}/follow", 999_999_999L).with(as(buyer)))
                .andExpect(status().isNotFound());
        mockMvc.perform(put("/api/organizations/{id}/follow", inactive.getId()).with(as(buyer)))
                .andExpect(status().isNotFound());
        mockMvc.perform(put("/api/organizations/{id}/follow", suspended.getId()).with(as(buyer)))
                .andExpect(status().isNotFound());

        mockMvc.perform(get("/api/organizations/{id}/follow", 999_999_999L).with(anonymous()))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/organizations/{id}/follow", inactive.getId()).with(anonymous()))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/organizations/{id}/follow", suspended.getId()).with(as(buyer)))
                .andExpect(status().isNotFound());

        assertThat(rows(inactive)).isZero();
        assertThat(rows(suspended)).isZero();
    }

    @Test
    void unfollow_ShopThatIsNoLongerPublic_ShouldStillWork() throws Exception {

        follow(buyer, shop).andExpect(jsonPath("$.followers").value(1));
        follow(other, shop).andExpect(jsonPath("$.followers").value(2));

        jdbc.update("UPDATE organizations SET status = 'SUSPENDED' WHERE id = ?", shop.getId());

        unfollow(buyer, shop)
                .andExpect(jsonPath("$.following").value(false))
                .andExpect(jsonPath("$.followers").value(1));

        assertThat(rows(shop)).isEqualTo(1);

        // A shop that does not exist: nothing to delete, still no error.
        mockMvc.perform(delete("/api/organizations/{id}/follow", 999_999_999L).with(as(buyer)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.following").value(false))
                .andExpect(jsonPath("$.followers").value(0));
    }

    // ------------------------------------------------------------------- state

    @Test
    void state_ShouldShowTheCountToEveryoneAndFollowingOnlyToTheFollower() throws Exception {

        mockMvc.perform(get("/api/organizations/{id}/follow", shop.getId()).with(anonymous()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.following").value(false))
                .andExpect(jsonPath("$.followers").value(0));

        follow(buyer, shop);

        MvcResult guest = mockMvc.perform(
                        get("/api/organizations/{id}/follow", shop.getId()).with(anonymous())
                )
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.following").value(false))
                .andExpect(jsonPath("$.followers").value(1))
                .andReturn();

        assertThat(body(guest).size()).as("only following and followers").isEqualTo(2);

        mockMvc.perform(get("/api/organizations/{id}/follow", shop.getId()).with(as(buyer)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.following").value(true))
                .andExpect(jsonPath("$.followers").value(1));

        mockMvc.perform(get("/api/organizations/{id}/follow", shop.getId()).with(as(other)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.following").value(false))
                .andExpect(jsonPath("$.followers").value(1));
    }

    @Test
    void state_WithABearerToken_ShouldRecogniseTheCallerOnThePublicRoute() throws Exception {

        follow(buyer, shop);

        mockMvc.perform(
                        get("/api/organizations/{id}/follow", shop.getId())
                                .header(HttpHeaders.AUTHORIZATION, bearer(buyer))
                )
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.following").value(true))
                .andExpect(jsonPath("$.followers").value(1));

        mockMvc.perform(
                        get("/api/organizations/{id}/follow", shop.getId())
                                .header(HttpHeaders.AUTHORIZATION, bearer(other))
                )
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.following").value(false))
                .andExpect(jsonPath("$.followers").value(1));

        // No header and a token that is not valid both read the shop as a guest.
        mockMvc.perform(get("/api/organizations/{id}/follow", shop.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.following").value(false))
                .andExpect(jsonPath("$.followers").value(1));

        mockMvc.perform(
                        get("/api/organizations/{id}/follow", shop.getId())
                                .header(HttpHeaders.AUTHORIZATION, "Bearer not-a-token")
                )
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.following").value(false))
                .andExpect(jsonPath("$.followers").value(1));

        // The write stays closed without a valid token.
        mockMvc.perform(put("/api/organizations/{id}/follow", shop.getId()))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(
                        put("/api/organizations/{id}/follow", shop.getId())
                                .header(HttpHeaders.AUTHORIZATION, bearer(other))
                )
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.following").value(true))
                .andExpect(jsonPath("$.followers").value(2));
    }

    // ------------------------------------------------------------ followed shops

    @Test
    void followedShops_ShouldListPublicShopsNewestFirstWithTheirFields() throws Exception {

        UploadedFile logo = uploadedFileRepository.saveAndFlush(
                UploadedFile.builder()
                        .originalName("logo.png")
                        .storedName(UUID.randomUUID() + ".png")
                        .contentType("image/png")
                        .size(10L)
                        .uploadedAt(LocalDateTime.now())
                        .build()
        );
        fileIds.add(logo.getId());

        shop.setLogoFile(logo);
        shop = organizationRepository.saveAndFlush(shop);

        jdbc.update(
                "INSERT INTO seller_applications(user_id, seller_type, store_name, phone, city, "
                        + "category_ids, status, organization_id, created_at, updated_at) "
                        + "VALUES(?, 'BUSINESS', ?, '+38344111222', 'Prishtinë', ?, 'APPROVED', ?, "
                        + "UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))",
                other.getId(),
                shop.getName(),
                String.valueOf(category.getId()),
                shop.getId()
        );

        saveProduct(shop, ProductStatus.ACTIVE);
        saveProduct(shop, ProductStatus.ACTIVE);
        saveProduct(shop, ProductStatus.INACTIVE);
        saveProduct(shop, ProductStatus.OUT_OF_STOCK);

        Organization newer = saveShop("Më i ri", OrganizationStatus.ACTIVE);
        Organization closed = saveShop("Mbyllur", OrganizationStatus.ACTIVE);
        Organization notFollowed = saveShop("Tjetër", OrganizationStatus.ACTIVE);

        follow(buyer, shop);
        follow(buyer, newer);
        follow(buyer, closed);
        follow(other, notFollowed);

        setFollowedHoursAgo(buyer, shop, 5);
        setFollowedHoursAgo(buyer, closed, 3);
        setFollowedHoursAgo(buyer, newer, 1);

        // No longer public: left out of the list, the follow itself stays.
        jdbc.update("UPDATE organizations SET status = 'INACTIVE' WHERE id = ?", closed.getId());

        MvcResult result = mockMvc.perform(get("/api/users/me/followed-shops").with(as(buyer)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].organizationId").value(newer.getId()))
                .andExpect(jsonPath("$[0].name").value(newer.getName()))
                .andExpect(jsonPath("$[0].logoUrl").isEmpty())
                .andExpect(jsonPath("$[0].city").doesNotExist())
                .andExpect(jsonPath("$[0].productCount").value(0))
                .andExpect(jsonPath("$[1].organizationId").value(shop.getId()))
                .andExpect(jsonPath("$[1].name").value(shop.getName()))
                .andExpect(jsonPath("$[1].logoUrl").value("/api/files/" + logo.getId()))
                .andExpect(jsonPath("$[1].city").value("Prishtinë"))
                .andExpect(jsonPath("$[1].productCount").value(2))
                .andReturn();

        JsonNode list = body(result);

        assertThat(list.get(0).has("logoUrl")).as("logoUrl is null, not missing").isTrue();
        assertThat(list.get(0).size()).as("a shop without a city has no city field").isEqualTo(5);
        assertThat(list.get(1).size()).isEqualTo(6);

        Instant newerAt = Instant.parse(list.get(0).get("followedAt").asText());
        Instant shopAt = Instant.parse(list.get(1).get("followedAt").asText());
        assertThat(newerAt).isAfter(shopAt);
        assertThat(newerAt).isBefore(Instant.now().minusSeconds(30 * 60));
        assertThat(newerAt).isAfter(Instant.now().minusSeconds(90 * 60));

        assertThat(rows(closed)).isEqualTo(1);

        mockMvc.perform(get("/api/users/me/followed-shops").with(as(other)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].organizationId").value(notFollowed.getId()));

        unfollow(other, notFollowed);

        mockMvc.perform(get("/api/users/me/followed-shops").with(as(other)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));
    }

    // ---------------------------------------------------------- account deletion

    @Test
    void deletingTheAccount_ShouldRemoveItsFollows() throws Exception {

        Organization second = saveShop("I dyti", OrganizationStatus.ACTIVE);

        follow(buyer, shop);
        follow(buyer, second);
        follow(other, shop).andExpect(jsonPath("$.followers").value(2));

        mockMvc.perform(
                        delete("/api/users/me")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"currentPassword\":\"" + PASSWORD + "\"}")
                                .with(as(buyer))
                )
                .andExpect(status().isNoContent());

        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM shop_follows WHERE user_id = ?",
                Long.class,
                buyer.getId()
        )).isZero();
        assertThat(rows(shop)).as("the other follower is kept").isEqualTo(1);

        mockMvc.perform(get("/api/organizations/{id}/follow", shop.getId()).with(anonymous()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.followers").value(1));
        mockMvc.perform(get("/api/organizations/{id}/follow", second.getId()).with(anonymous()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.followers").value(0));
    }

    @Test
    void followersOfAnAccountDeletedByAnAdministrator_ShouldNotBeCounted() throws Exception {

        follow(buyer, shop);
        follow(other, shop).andExpect(jsonPath("$.followers").value(2));

        // The administrator's delete marks the account, it does not go through the user's own deletion.
        jdbc.update(
                "UPDATE users SET status = 'INACTIVE', deleted_at = UTC_TIMESTAMP(6) WHERE id = ?",
                buyer.getId()
        );

        mockMvc.perform(get("/api/organizations/{id}/follow", shop.getId()).with(anonymous()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.followers").value(1));
    }

    // ----------------------------------------------------------------- helpers

    private org.springframework.test.web.servlet.ResultActions follow(
            User follower,
            Organization organization
    ) throws Exception {
        return mockMvc.perform(
                        put("/api/organizations/{id}/follow", organization.getId()).with(as(follower))
                )
                .andExpect(status().isOk());
    }

    private org.springframework.test.web.servlet.ResultActions unfollow(
            User follower,
            Organization organization
    ) throws Exception {
        return mockMvc.perform(
                        delete("/api/organizations/{id}/follow", organization.getId()).with(as(follower))
                )
                .andExpect(status().isOk());
    }

    private RequestPostProcessor as(User user) {
        return user(user.getEmail()).roles(user.getRole().getName());
    }

    private String bearer(User user) {
        return "Bearer " + jwtService.generateToken(user.getEmail());
    }

    private JsonNode body(MvcResult result) throws Exception {
        return objectMapper.readTree(result.getResponse().getContentAsString());
    }

    private long rows(Organization organization) {
        return jdbc.queryForObject(
                "SELECT COUNT(*) FROM shop_follows WHERE organization_id = ?",
                Long.class,
                organization.getId()
        );
    }

    private Object followedAt(User follower, Organization organization) {
        return jdbc.queryForObject(
                "SELECT created_at FROM shop_follows WHERE user_id = ? AND organization_id = ?",
                Object.class,
                follower.getId(),
                organization.getId()
        );
    }

    private void setFollowedHoursAgo(User follower, Organization organization, int hours) {
        int updated = jdbc.update(
                "UPDATE shop_follows SET created_at = DATE_SUB(UTC_TIMESTAMP(6), INTERVAL ? HOUR) "
                        + "WHERE user_id = ? AND organization_id = ?",
                hours,
                follower.getId(),
                organization.getId()
        );
        assertThat(updated).isEqualTo(1);
    }

    private static String suffix() {
        return UUID.randomUUID().toString().substring(0, 8);
    }

    private Organization saveShop(String name, OrganizationStatus status) {
        String suffix = suffix();

        Organization saved = organizationRepository.saveAndFlush(
                Organization.builder()
                        .name(name + " " + suffix)
                        .slug("follow-" + suffix)
                        .status(status)
                        .build()
        );

        organizationIds.add(saved.getId());
        return saved;
    }

    private void saveProduct(Organization organization, ProductStatus status) {
        productRepository.saveAndFlush(
                Product.builder()
                        .name("Followed shop product " + suffix())
                        .description("Product used by shop follow tests")
                        .brand("Omnia")
                        .price(new BigDecimal("19.99"))
                        .stock(5)
                        .category(category)
                        .organization(organization)
                        .status(status)
                        .build()
        );
    }

    private User saveUser() {
        Role role = roleRepository.findByName("USER")
                .orElseGet(() -> roleRepository.saveAndFlush(
                        Role.builder().name("USER").build()
                ));

        String id = "sf" + UUID.randomUUID().toString().replace("-", "").substring(0, 20);

        User saved = userRepository.saveAndFlush(
                User.builder()
                        .firstName("Shop")
                        .lastName("Follower")
                        .username(id)
                        .email(id + "@example.test")
                        .passwordHash(passwordEncoder.encode(PASSWORD))
                        .role(role)
                        .emailVerified(true)
                        .build()
        );

        userIds.add(saved.getId());
        return saved;
    }
}
