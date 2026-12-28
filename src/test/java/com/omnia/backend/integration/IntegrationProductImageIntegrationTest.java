package com.omnia.backend.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.omnia.backend.entity.Category;
import com.omnia.backend.entity.Organization;
import com.omnia.backend.entity.Role;
import com.omnia.backend.entity.User;
import com.omnia.backend.enums.CategoryKind;
import com.omnia.backend.enums.CategoryStatus;
import com.omnia.backend.enums.OrganizationStatus;
import com.omnia.backend.repository.CategoryRepository;
import com.omnia.backend.repository.OrganizationRepository;
import com.omnia.backend.repository.RoleRepository;
import com.omnia.backend.repository.UserRepository;
import com.omnia.backend.security.jwt.JwtService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Product photos through the integration API: a picture is stored and attached in one step, only
 * to a product of the token's own shop, under the app's own file and gallery rules.
 */
class IntegrationProductImageIntegrationTest extends AbstractIntegrationTest {

    private static final String PRODUCTS = "/api/integrations/v1/products";
    private static Path uploadDirectory;

    @DynamicPropertySource
    static void configureFileStorage(DynamicPropertyRegistry registry) {
        if (uploadDirectory == null) {
            try {
                uploadDirectory = Files.createTempDirectory("omnia-integration-image-");
            } catch (IOException exception) {
                throw new IllegalStateException("Could not create test upload directory", exception);
            }
        }
        registry.add("app.file.upload-dir", () -> uploadDirectory.toString());
        registry.add("app.file.max-size", () -> "5MB");
    }

    @Autowired private OrganizationRepository organizationRepository;
    @Autowired private CategoryRepository categoryRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private JwtService jwtService;
    @Autowired private JdbcTemplate jdbc;

    private final List<Long> userIds = new ArrayList<>();
    private final List<Long> organizationIds = new ArrayList<>();

    private User owner;
    private User otherOwner;
    private Organization shop;
    private Organization otherShop;
    private Category category;
    private String token;
    private long product;

    @BeforeEach
    void setUp() throws Exception {
        owner = saveUser("USER", null);
        otherOwner = saveUser("USER", null);
        shop = saveShop();
        otherShop = saveShop();
        member(shop, owner);
        member(otherShop, otherOwner);
        category = categoryRepository.saveAndFlush(Category.builder().name("Images " + UUID.randomUUID())
                .description("Category used by integration image tests").status(CategoryStatus.ACTIVE)
                .kind(CategoryKind.GENERAL).build());
        grant(shop);
        grant(otherShop);
        token = token(owner, shop, "PRODUCTS_WRITE");
        product = product(token, "SKU-1");
    }

    @AfterEach
    void cleanUp() {
        for (Long organizationId : organizationIds) {
            List<Long> fileIds = jdbc.queryForList("SELECT i.uploaded_file_id FROM product_images i JOIN products p "
                    + "ON p.id = i.product_id WHERE p.organization_id = ? AND i.uploaded_file_id IS NOT NULL", Long.class,
                    organizationId);
            jdbc.update("DELETE FROM product_images WHERE product_id IN (SELECT id FROM products WHERE organization_id = ?)", organizationId);
            for (Long fileId : fileIds) {
                jdbc.update("DELETE FROM uploaded_files WHERE id = ?", fileId);
            }
            jdbc.update("DELETE FROM notification_inbox WHERE organization_id = ?", organizationId);
            jdbc.update("DELETE FROM products WHERE organization_id = ?", organizationId);
            jdbc.update("DELETE FROM integration_tokens WHERE organization_id = ?", organizationId);
            jdbc.update("DELETE FROM organization_category_permissions WHERE organization_id = ?", organizationId);
            jdbc.update("DELETE FROM organization_members WHERE organization_id = ?", organizationId);
            jdbc.update("DELETE FROM organizations WHERE id = ?", organizationId);
        }
        jdbc.update("DELETE FROM categories WHERE id = ?", category.getId());
        for (Long userId : userIds) {
            jdbc.update("DELETE FROM users WHERE id = ?", userId);
        }
    }

    @Test
    void aPictureIsStoredAndAttachedAndTheFirstOneIsTheCover() throws Exception {
        // An administrator named like the token must not become the file's uploader.
        long tokenId = jdbc.queryForObject("SELECT MAX(id) FROM integration_tokens WHERE organization_id = ?",
                Long.class, shop.getId());
        saveUser("ADMIN", "integration-token-" + tokenId);

        long first = body(upload(token, "SKU-1", jpeg(1))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.cover").value(true))
                .andExpect(jsonPath("$.position").value(0))
                .andExpect(jsonPath("$.url").exists())
                .andReturn()).get("id").asLong();
        long second = body(upload(token, "SKU-1", jpeg(2))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.cover").value(false))
                .andExpect(jsonPath("$.position").value(1))
                .andReturn()).get("id").asLong();

        // The same picture again (a retry) adds nothing.
        upload(token, "SKU-1", jpeg(1)).andExpect(status().isOk()).andExpect(jsonPath("$.id").value(first));
        assertThat(imagesOf(product)).isEqualTo(2);

        mockMvc.perform(get(PRODUCTS + "/SKU-1/images").header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].id").value(first))
                .andExpect(jsonPath("$[1].id").value(second));
        // Buyers see them like any other photo of the product.
        mockMvc.perform(get("/api/product-images/product/" + product))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(2));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM uploaded_files f JOIN product_images i ON i.uploaded_file_id = f.id "
                + "WHERE i.product_id = ? AND f.uploaded_by IS NULL", Integer.class, product)).isEqualTo(2);
    }

    @Test
    void photosCanBeReorderedAndRemoved() throws Exception {
        long first = body(upload(token, "SKU-1", jpeg(1)).andExpect(status().isCreated()).andReturn()).get("id").asLong();
        long second = body(upload(token, "SKU-1", jpeg(2)).andExpect(status().isCreated()).andReturn()).get("id").asLong();

        mockMvc.perform(put(PRODUCTS + "/SKU-1/images/order").header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"imageIds\":[" + second + "," + first + "]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(second))
                .andExpect(jsonPath("$[0].cover").value(true))
                .andExpect(jsonPath("$[1].id").value(first))
                .andExpect(jsonPath("$[1].cover").value(false));

        long filesBefore = storedFiles();
        remove(token, "SKU-1", second).andExpect(status().isNoContent());
        assertThat(storedFiles()).as("the picture goes with its photo").isEqualTo(filesBefore - 1);
        mockMvc.perform(get(PRODUCTS + "/SKU-1/images").header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].id").value(first))
                .andExpect(jsonPath("$[0].cover").value(true));
        remove(token, "SKU-1", second).andExpect(status().isNotFound());
    }

    @Test
    void aTokenReachesOnlyThePhotosOfItsOwnShopsProducts() throws Exception {
        long mine = body(upload(token, "SKU-1", jpeg(1)).andExpect(status().isCreated()).andReturn()).get("id").asLong();
        product(token, "SKU-2");
        String otherToken = token(otherOwner, otherShop, "PRODUCTS_WRITE");
        product(otherToken, "THEIRS");

        // Another shop: the product is not there for it.
        upload(otherToken, "SKU-1", jpeg(2)).andExpect(status().isNotFound());
        mockMvc.perform(get(PRODUCTS + "/SKU-1/images").header(HttpHeaders.AUTHORIZATION, "Bearer " + otherToken))
                .andExpect(status().isNotFound());
        // Neither through a product of its own, nor of the same shop, can a photo of another product be removed.
        remove(otherToken, "THEIRS", mine).andExpect(status().isNotFound());
        remove(token, "SKU-2", mine).andExpect(status().isNotFound());
        mockMvc.perform(put(PRODUCTS + "/THEIRS/images/order").header(HttpHeaders.AUTHORIZATION, "Bearer " + otherToken)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"imageIds\":[" + mine + "]}"))
                .andExpect(status().is4xxClientError());
        assertThat(imagesOf(product)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT product_id FROM product_images WHERE id = ?", Long.class, mine))
                .isEqualTo(product);
    }

    @Test
    void scopesAndTheShopsCategoryPermissionStillDecide() throws Exception {
        String stockOnly = token(owner, shop, "STOCK_WRITE");
        String ordersOnly = token(owner, shop, "ORDERS_READ", "ORDERS_WRITE");
        upload(stockOnly, "SKU-1", jpeg(1)).andExpect(status().isForbidden());
        upload(ordersOnly, "SKU-1", jpeg(1)).andExpect(status().isForbidden());
        mockMvc.perform(get(PRODUCTS + "/SKU-1/images").header(HttpHeaders.AUTHORIZATION, "Bearer " + ordersOnly))
                .andExpect(status().isForbidden());
        mockMvc.perform(get(PRODUCTS + "/SKU-1/images").header(HttpHeaders.AUTHORIZATION, "Bearer " + stockOnly))
                .andExpect(status().isOk());

        // The platform took away the shop's right to change products in this category.
        jdbc.update("UPDATE organization_category_permissions SET can_update = FALSE WHERE organization_id = ?",
                shop.getId());
        long filesBefore = storedFiles();
        upload(token, "SKU-1", jpeg(1)).andExpect(status().isForbidden());
        assertThat(imagesOf(product)).isZero();
        assertThat(storedFiles()).as("a refused upload leaves no stored file").isEqualTo(filesBefore);
    }

    @Test
    void whatIsNotAPictureIsRefusedAndAListingHasItsUsualLimit() throws Exception {
        upload(token, "SKU-1", new MockMultipartFile("file", "note.jpg", "image/jpeg", "not a picture".getBytes()))
                .andExpect(status().isBadRequest());
        upload(token, "SKU-1", new MockMultipartFile("file", "empty.jpg", "image/jpeg", new byte[0]))
                .andExpect(status().isBadRequest());
        mockMvc.perform(multipart(PRODUCTS + "/SKU-1/images").header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isBadRequest());
        upload(token, "MISSING", jpeg(1)).andExpect(status().isNotFound());
        assertThat(imagesOf(product)).isZero();

        for (int i = 1; i <= 10; i++) {
            upload(token, "SKU-1", jpeg(i)).andExpect(status().isCreated());
        }
        long filesBefore = storedFiles();
        upload(token, "SKU-1", jpeg(11)).andExpect(status().isBadRequest());
        assertThat(imagesOf(product)).isEqualTo(10);
        assertThat(storedFiles()).as("a photo over the limit leaves no stored file").isEqualTo(filesBefore);

        // A product removed in Omnia keeps its photos as they are.
        jdbc.update("UPDATE products SET status = 'INACTIVE' WHERE id = ?", product);
        upload(token, "SKU-1", jpeg(12)).andExpect(status().isConflict());
    }

    // ----------------------------------------------------------------- helpers

    /** A small JPEG; {@code n} makes each one a different picture. */
    private MockMultipartFile jpeg(int n) {
        byte[] bytes = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0x00, 0x10, 0x4A, 0x46, 0x49, 0x46, 0x00,
                0x01, 0x01, 0x00, 0x00, 0x01, 0x00, 0x01, 0x00, (byte) n, (byte) 0xFF, (byte) 0xD9};
        return new MockMultipartFile("file", "photo-" + n + ".jpg", "image/jpeg", bytes);
    }

    private ResultActions upload(String rawToken, String externalId, MockMultipartFile file) throws Exception {
        return mockMvc.perform(multipart(PRODUCTS + "/{externalId}/images", externalId).file(file)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + rawToken));
    }

    private ResultActions remove(String rawToken, String externalId, long imageId) throws Exception {
        return mockMvc.perform(delete(PRODUCTS + "/{externalId}/images/{imageId}", externalId, imageId)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + rawToken));
    }

    /** Picture files on disk in this test's own upload directory. */
    private long storedFiles() throws IOException {
        try (java.util.stream.Stream<Path> paths = Files.walk(uploadDirectory)) {
            return paths.filter(Files::isRegularFile).count();
        }
    }

    private int imagesOf(long productId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM product_images WHERE product_id = ?", Integer.class, productId);
    }

    private long product(String rawToken, String externalId) throws Exception {
        return body(mockMvc.perform(put(PRODUCTS + "/{externalId}", externalId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + rawToken).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Çanta\",\"description\":\"Një përshkrim i mjaftueshëm për produktin.\","
                                + "\"price\":20.00,\"stock\":3,\"categoryId\":" + category.getId() + "}"))
                .andExpect(status().isCreated()).andReturn()).get("id").asLong();
    }

    private String token(User user, Organization organization, String... scopes) throws Exception {
        MvcResult created = mockMvc.perform(post("/api/organizations/" + organization.getId() + "/integration-tokens")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtService.generateToken(user.getEmail()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Test\",\"scopes\":[\"" + String.join("\",\"", scopes) + "\"]}"))
                .andExpect(status().isCreated()).andReturn();
        return body(created).get("token").asText();
    }

    private JsonNode body(MvcResult result) throws Exception {
        return objectMapper.readTree(result.getResponse().getContentAsString());
    }

    private void member(Organization organization, User user) {
        jdbc.update("INSERT INTO organization_members(organization_id, user_id, membership_role, status) VALUES(?,?,'OWNER','ACTIVE')",
                organization.getId(), user.getId());
    }

    private void grant(Organization organization) {
        jdbc.update("INSERT INTO organization_category_permissions(organization_id, category_id, can_create, can_update, "
                + "can_delete, status) VALUES(?,?,TRUE,TRUE,FALSE,'ACTIVE')", organization.getId(), category.getId());
    }

    private Organization saveShop() {
        String id = UUID.randomUUID().toString();
        Organization saved = organizationRepository.saveAndFlush(Organization.builder()
                .name("Image shop " + id).slug("image-shop-" + id).status(OrganizationStatus.ACTIVE).build());
        organizationIds.add(saved.getId());
        return saved;
    }

    private User saveUser(String roleName, String username) {
        Role role = roleRepository.findByName(roleName)
                .orElseGet(() -> roleRepository.saveAndFlush(Role.builder().name(roleName).build()));
        String id = "img" + UUID.randomUUID().toString().replace("-", "");
        User saved = userRepository.saveAndFlush(User.builder().firstName("Image").lastName("Tester")
                .username(username == null ? id : username).email(id + "@example.test").passwordHash("unused").role(role)
                .emailVerified(true).build());
        userIds.add(saved.getId());
        return saved;
    }
}
