package com.omnia.backend.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.omnia.backend.entity.Category;
import com.omnia.backend.entity.Organization;
import com.omnia.backend.entity.OrganizationCategoryPermission;
import com.omnia.backend.entity.OrganizationMember;
import com.omnia.backend.entity.User;
import com.omnia.backend.enums.CategoryKind;
import com.omnia.backend.enums.CategoryStatus;
import com.omnia.backend.enums.OrganizationMemberRole;
import com.omnia.backend.enums.OrganizationMemberStatus;
import com.omnia.backend.enums.OrganizationPermissionStatus;
import com.omnia.backend.enums.OrganizationStatus;
import com.omnia.backend.repository.CategoryRepository;
import com.omnia.backend.repository.OrganizationCategoryPermissionRepository;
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
 * "Riaktivizo" on real MySQL: who may put a deactivated product back in the catalog, and that a
 * listing the platform took down stays with the platform administrator. Not @Transactional:
 * every request commits as in production.
 */
class ProductReactivationIntegrationTest extends AbstractIntegrationTest {

    private static final String SUPER = "react-super@example.com";
    private static final String SELLER = "react-seller@example.com";
    private static final String BUYER = "react-buyer@example.com";
    private static final String OUTSIDER = "react-outsider@example.com";

    @Autowired private CategoryRepository categoryRepository;
    @Autowired private OrganizationRepository organizationRepository;
    @Autowired private OrganizationMemberRepository memberRepository;
    @Autowired private OrganizationCategoryPermissionRepository permissionRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private JdbcTemplate jdbc;

    private Organization company;
    private Organization otherCompany;
    private Category category;
    private final List<Long> products = new ArrayList<>();

    @BeforeEach
    void setUp() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        User superAdmin = ensureUser(SUPER, "react_super", "SUPER_ADMIN");
        User seller = ensureUser(SELLER, "react_seller", "USER");
        ensureUser(BUYER, "react_buyer", "USER");
        User outsider = ensureUser(OUTSIDER, "react_outsider", "USER");
        company = organizationRepository.save(Organization.builder().name("Dyqani " + suffix)
                .slug("dyqani-" + suffix).status(OrganizationStatus.ACTIVE).build());
        otherCompany = organizationRepository.save(Organization.builder().name("Tjetri " + suffix)
                .slug("tjetri-" + suffix).status(OrganizationStatus.ACTIVE).build());
        memberRepository.save(OrganizationMember.builder().organization(company).user(seller)
                .membershipRole(OrganizationMemberRole.OWNER).status(OrganizationMemberStatus.ACTIVE).build());
        // The outsider owns another shop: being a seller somewhere gives no right here.
        memberRepository.save(OrganizationMember.builder().organization(otherCompany).user(outsider)
                .membershipRole(OrganizationMemberRole.OWNER).status(OrganizationMemberStatus.ACTIVE).build());
        category = categoryRepository.save(Category.builder().name("Elektronikë " + suffix)
                .status(CategoryStatus.ACTIVE).kind(CategoryKind.GENERAL).build());
        for (Organization organization : List.of(company, otherCompany)) {
            permissionRepository.save(OrganizationCategoryPermission.builder().organization(organization)
                    .category(category).canCreate(true).canUpdate(true).canDelete(true)
                    .status(OrganizationPermissionStatus.ACTIVE).grantedBy(superAdmin).build());
        }
    }

    @AfterEach
    void tearDown() {
        for (Organization organization : List.of(company, otherCompany)) {
            Long id = organization.getId();
            jdbc.update("DELETE FROM notification_inbox WHERE organization_id = ?", id);
            jdbc.update("DELETE FROM product_reports WHERE organization_id = ?", id);
            jdbc.update("DELETE FROM products WHERE organization_id = ?", id);
            jdbc.update("DELETE FROM organization_category_permissions WHERE organization_id = ?", id);
            jdbc.update("DELETE FROM organization_members WHERE organization_id = ?", id);
            organizationRepository.deleteById(id);
        }
        jdbc.update("DELETE FROM categories WHERE id = ?", category.getId());
        jdbc.update("DELETE FROM admin_action_log WHERE actor_id IN (SELECT id FROM users WHERE email LIKE 'react-%')");
    }

    private User ensureUser(String email, String username, String role) {
        return userRepository.findByEmail(email).orElseGet(() -> userRepository.saveAndFlush(User.builder()
                .firstName("Test").lastName(username).username(username).email(email).passwordHash("hash")
                .role(roleRepository.findByName(role).orElseThrow()).emailVerified(true).build()));
    }

    private ResultActions as(String email, MockHttpServletRequestBuilder request) throws Exception {
        return mockMvc.perform(request.with(user(email).roles(SUPER.equals(email) ? "SUPER_ADMIN" : "USER")));
    }

    private JsonNode body(ResultActions result) throws Exception {
        return objectMapper.readTree(result.andReturn().getResponse().getContentAsString());
    }

    private long createProduct() throws Exception {
        long id = body(as(SUPER, post("/api/products").contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"Telefon\",\"price\":120.00,\"stock\":3,\"categoryId\":" + category.getId()
                        + ",\"organizationId\":" + company.getId() + "}")).andExpect(status().isCreated()))
                .get("id").asLong();
        products.add(id);
        return id;
    }

    private String statusOf(long productId) {
        return jdbc.queryForObject("SELECT status FROM products WHERE id = ?", String.class, productId);
    }

    private boolean moderationHidden(long productId) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT moderation_hidden FROM products WHERE id = ?", Boolean.class, productId));
    }

    private ResultActions activate(String email, long productId) throws Exception {
        return as(email, post("/api/products/{id}/activate", productId));
    }

    @Test
    void sellerReactivatesTheProductTheyDeactivated() throws Exception {
        long product = createProduct();

        as(SELLER, delete("/api/products/{id}", product)).andExpect(status().isNoContent());
        assertEquals("INACTIVE", statusOf(product));
        assertEquals(false, moderationHidden(product));
        mockMvc.perform(get("/api/products/{id}", product)).andExpect(status().isNotFound());
        as(SELLER, get("/api/products/{id}", product))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("INACTIVE"))
                .andExpect(jsonPath("$.moderationHidden").value(false));

        activate(SELLER, product)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(product))
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.moderationHidden").value(false));
        assertEquals("ACTIVE", statusOf(product));
        mockMvc.perform(get("/api/products/{id}", product)).andExpect(status().isOk());

        // Nothing to reactivate any more.
        activate(SELLER, product).andExpect(status().isConflict());
        activate(SUPER, product).andExpect(status().isConflict());
    }

    @Test
    void onlyTheCompanyWithDeletePermissionOrAnAdminMayReactivate() throws Exception {
        long product = createProduct();
        as(SELLER, delete("/api/products/{id}", product)).andExpect(status().isNoContent());

        mockMvc.perform(post("/api/products/{id}/activate", product)).andExpect(status().isUnauthorized());
        activate(BUYER, product).andExpect(status().isForbidden());
        activate(OUTSIDER, product).andExpect(status().isForbidden());
        assertEquals("INACTIVE", statusOf(product));

        // Without "delete" on the category the seller can neither deactivate nor reactivate.
        jdbc.update("UPDATE organization_category_permissions SET can_delete = FALSE WHERE organization_id = ?",
                company.getId());
        activate(SELLER, product).andExpect(status().isForbidden());
        assertEquals("INACTIVE", statusOf(product));
        jdbc.update("UPDATE organization_category_permissions SET can_delete = TRUE WHERE organization_id = ?",
                company.getId());

        // A member whose membership is no longer active loses the right too.
        jdbc.update("UPDATE organization_members SET status = 'INACTIVE' WHERE organization_id = ?",
                company.getId());
        activate(SELLER, product).andExpect(status().isForbidden());
        jdbc.update("UPDATE organization_members SET status = 'ACTIVE' WHERE organization_id = ?",
                company.getId());

        // A suspended company cannot put listings back.
        jdbc.update("UPDATE organizations SET status = 'SUSPENDED' WHERE id = ?", company.getId());
        activate(SELLER, product).andExpect(status().isForbidden());
        assertEquals("INACTIVE", statusOf(product));
        jdbc.update("UPDATE organizations SET status = 'ACTIVE' WHERE id = ?", company.getId());

        activate(SUPER, product).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ACTIVE"));
        activate(SUPER, 999_999_999L).andExpect(status().isNotFound());
    }

    @Test
    void aListingHiddenByAReportStaysWithTheAdministrator() throws Exception {
        long product = createProduct();
        long reportId = body(as(BUYER, post("/api/products/{id}/reports", product)
                .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"PROHIBITED\"}"))
                .andExpect(status().isCreated())).get("id").asLong();
        as(SUPER, post("/api/admin/product-reports/{id}/hide", reportId)).andExpect(status().isOk());
        assertEquals(true, moderationHidden(product));

        as(SELLER, get("/api/products/{id}", product))
                .andExpect(jsonPath("$.status").value("INACTIVE"))
                .andExpect(jsonPath("$.moderationHidden").value(true));
        activate(SELLER, product).andExpect(status().isForbidden());
        // Deactivating it again as the seller does not launder the moderation mark.
        as(SELLER, delete("/api/products/{id}", product)).andExpect(status().isNoContent());
        activate(SELLER, product).andExpect(status().isForbidden());
        assertEquals("INACTIVE", statusOf(product));
        assertEquals(true, moderationHidden(product));

        activate(SUPER, product).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.moderationHidden").value(false));

        // Back to normal: the seller's own deactivation is the seller's to undo.
        as(SELLER, delete("/api/products/{id}", product)).andExpect(status().isNoContent());
        activate(SELLER, product).andExpect(status().isOk());
        assertEquals("ACTIVE", statusOf(product));
    }

    @Test
    void theModerationRestoreClearsTheMark() throws Exception {
        long product = createProduct();
        long reportId = body(as(BUYER, post("/api/products/{id}/reports", product)
                .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"FRAUD\"}"))
                .andExpect(status().isCreated())).get("id").asLong();
        as(SUPER, post("/api/admin/product-reports/{id}/hide", reportId)).andExpect(status().isOk());
        as(SUPER, post("/api/admin/product-reports/{id}/restore", reportId)).andExpect(status().isOk());
        assertEquals(false, moderationHidden(product));

        as(SELLER, delete("/api/products/{id}", product)).andExpect(status().isNoContent());
        activate(SELLER, product).andExpect(status().isOk());
    }

    @Test
    void aProductDeactivatedByAnAdministratorStaysWithTheAdministrator() throws Exception {
        long product = createProduct();
        as(SUPER, delete("/api/products/{id}", product)).andExpect(status().isNoContent());
        assertEquals(true, moderationHidden(product));

        activate(SELLER, product).andExpect(status().isForbidden());
        assertEquals("INACTIVE", statusOf(product));
        activate(SUPER, product).andExpect(status().isOk());
        assertEquals(false, moderationHidden(product));
    }

    @Test
    void anAdministratorDeactivatingAnAlreadyInactiveProductDoesNotTakeItFromTheSeller() throws Exception {
        long product = createProduct();
        as(SELLER, delete("/api/products/{id}", product)).andExpect(status().isNoContent());
        as(SUPER, delete("/api/products/{id}", product)).andExpect(status().isNoContent());
        assertEquals(false, moderationHidden(product));
        activate(SELLER, product).andExpect(status().isOk());
    }

    @Test
    void aSellerCannotReactivateInAClosedCategoryOrPastThePrivateLimit() throws Exception {
        long product = createProduct();
        as(SELLER, delete("/api/products/{id}", product)).andExpect(status().isNoContent());

        jdbc.update("UPDATE categories SET status = 'INACTIVE' WHERE id = ?", category.getId());
        activate(SELLER, product).andExpect(status().isBadRequest());
        assertEquals("INACTIVE", statusOf(product));
        jdbc.update("UPDATE categories SET status = 'ACTIVE' WHERE id = ?", category.getId());

        // A private seller with 30 active products has no room for one more.
        jdbc.update("UPDATE organizations SET seller_type = 'PRIVATE' WHERE id = ?", company.getId());
        for (int i = 0; i < 30; i++) {
            createProduct();
        }
        activate(SELLER, product).andExpect(status().isBadRequest());
        assertEquals("INACTIVE", statusOf(product));

        as(SELLER, delete("/api/products/{id}", products.get(1))).andExpect(status().isNoContent());
        activate(SELLER, product).andExpect(status().isOk());
        assertEquals("ACTIVE", statusOf(product));
    }
}
