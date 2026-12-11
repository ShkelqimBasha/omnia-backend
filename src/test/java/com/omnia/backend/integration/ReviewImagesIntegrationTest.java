package com.omnia.backend.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.omnia.backend.config.FileStorageProperties;
import com.omnia.backend.entity.Category;
import com.omnia.backend.entity.Product;
import com.omnia.backend.entity.Review;
import com.omnia.backend.entity.Role;
import com.omnia.backend.entity.User;
import com.omnia.backend.enums.CategoryStatus;
import com.omnia.backend.enums.ProductStatus;
import com.omnia.backend.repository.CategoryRepository;
import com.omnia.backend.repository.ProductRepository;
import com.omnia.backend.repository.ReviewImageRepository;
import com.omnia.backend.repository.ReviewRepository;
import com.omnia.backend.repository.RoleRepository;
import com.omnia.backend.repository.UploadedFileRepository;
import com.omnia.backend.repository.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.anonymous;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Photos on reviews: upload and delete, the images field of every review list, who may read
 * the stored file, and what happens to photos when the review is deleted.
 */
class ReviewImagesIntegrationTest extends AbstractIntegrationTest {

    private static final byte[] JPEG_BYTES = {
            (byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0,
            0x00, 0x10, 0x4A, 0x46, 0x49, 0x46, 0x00, 0x01,
            0x01, 0x00, 0x00, 0x01, 0x00, 0x01, 0x00, 0x00,
            (byte) 0xFF, (byte) 0xD9
    };

    private static final byte[] PNG_BYTES = {
            (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
            0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52
    };

    @Autowired private ReviewRepository reviewRepository;
    @Autowired private ReviewImageRepository reviewImageRepository;
    @Autowired private UploadedFileRepository uploadedFileRepository;
    @Autowired private ProductRepository productRepository;
    @Autowired private CategoryRepository categoryRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private FileStorageProperties fileStorageProperties;
    @Autowired private JdbcTemplate jdbc;

    private final List<Long> userIds = new ArrayList<>();

    private User author;
    private User stranger;
    private User admin;
    private Category category;
    private Product product;
    private Review review;

    @BeforeEach
    void setUp() {
        author = saveUser("USER");
        stranger = saveUser("USER");
        admin = saveUser("SUPER_ADMIN");

        String suffix = UUID.randomUUID().toString().substring(0, 8);

        category = categoryRepository.saveAndFlush(
                Category.builder()
                        .name("Review photo category " + suffix)
                        .description("Category used by review photo tests")
                        .status(CategoryStatus.ACTIVE)
                        .build()
        );

        product = productRepository.saveAndFlush(
                Product.builder()
                        .name("Product with review photos " + suffix)
                        .description("Product used by review photo tests")
                        .brand("Omnia")
                        .price(new BigDecimal("49.99"))
                        .stock(5)
                        .category(category)
                        .status(ProductStatus.ACTIVE)
                        .build()
        );

        review = saveReview(author);
    }

    @AfterEach
    void cleanUp() throws IOException {
        List<String> storedNames = new ArrayList<>();

        for (Long userId : userIds) {
            storedNames.addAll(jdbc.queryForList(
                    "SELECT stored_name FROM uploaded_files WHERE uploaded_by = ?",
                    String.class,
                    userId
            ));
            jdbc.update("DELETE FROM reviews WHERE user_id = ?", userId);
            jdbc.update("DELETE FROM uploaded_files WHERE uploaded_by = ?", userId);
        }

        for (String storedName : storedNames) {
            Files.deleteIfExists(storedPath(storedName));
        }

        jdbc.update("DELETE FROM products WHERE id = ?", product.getId());
        jdbc.update("DELETE FROM categories WHERE id = ?", category.getId());

        for (Long userId : userIds) {
            jdbc.update("DELETE FROM users WHERE id = ?", userId);
        }
    }

    // ---------------------------------------------------------------- upload

    @Test
    void upload_ByAuthor_ShouldStoreThePhotoAndReturnTheReview() throws Exception {

        MvcResult result = mockMvc.perform(
                        multipart("/api/reviews/{reviewId}/images", review.getId())
                                .file(jpeg("first.jpg"))
                                .with(as(author))
                )
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(review.getId()))
                .andExpect(jsonPath("$.rating").value(5))
                .andExpect(jsonPath("$.images.length()").value(1))
                .andExpect(jsonPath("$.images[0].id").isNumber())
                .andReturn();

        JsonNode image = body(result).get("images").get(0);
        Long fileId = fileIdOf(image);

        assertThat(image.get("url").asText()).isEqualTo("/api/files/" + fileId);
        assertThat(image.size()).as("only id and url are exposed").isEqualTo(2);

        var stored = uploadedFileRepository.findById(fileId).orElseThrow();
        assertThat(stored.getContentType()).isEqualTo("image/jpeg");
        assertThat(Files.exists(storedPath(stored.getStoredName()))).isTrue();
        assertThat(photoCount()).isEqualTo(1);
    }

    @Test
    void upload_BySomeoneElse_ShouldBeForbiddenAndStoreNothing() throws Exception {

        mockMvc.perform(
                        multipart("/api/reviews/{reviewId}/images", review.getId())
                                .file(jpeg("not-mine.jpg"))
                                .with(as(stranger))
                )
                .andExpect(status().isForbidden());

        // Not even an administrator adds photos to somebody else's review.
        mockMvc.perform(
                        multipart("/api/reviews/{reviewId}/images", review.getId())
                                .file(jpeg("not-mine.jpg"))
                                .with(as(admin))
                )
                .andExpect(status().isForbidden());

        assertThat(photoCount()).isZero();
        assertThat(fileCount(stranger)).isZero();
        assertThat(fileCount(admin)).isZero();
    }

    @Test
    void upload_WithoutSignIn_ShouldBeUnauthorized() throws Exception {

        mockMvc.perform(
                        multipart("/api/reviews/{reviewId}/images", review.getId())
                                .file(jpeg("guest.jpg"))
                                .with(anonymous())
                )
                .andExpect(status().isUnauthorized());

        assertThat(photoCount()).isZero();
    }

    @Test
    void upload_ToMissingReview_ShouldReturnNotFound() throws Exception {

        mockMvc.perform(
                        multipart("/api/reviews/{reviewId}/images", 999_999_999L)
                                .file(jpeg("nowhere.jpg"))
                                .with(as(author))
                )
                .andExpect(status().isNotFound());

        assertThat(fileCount(author)).isZero();
    }

    @Test
    void upload_FourthPhoto_ShouldBeRefusedAndStoreNothing() throws Exception {

        upload("one.jpg");
        upload("two.jpg");
        upload("three.jpg");

        mockMvc.perform(
                        multipart("/api/reviews/{reviewId}/images", review.getId())
                                .file(jpeg("four.jpg"))
                                .with(as(author))
                )
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message")
                        .value("Të shumtën 3 foto për një vlerësim"));

        assertThat(photoCount()).isEqualTo(3);
        assertThat(fileCount(author)).as("the refused file is not stored").isEqualTo(3);
    }

    @Test
    void upload_WrongType_ShouldBeRefused() throws Exception {

        mockMvc.perform(
                        multipart("/api/reviews/{reviewId}/images", review.getId())
                                .file(new MockMultipartFile(
                                        "file",
                                        "notes.txt",
                                        "text/plain",
                                        "not an image".getBytes()
                                ))
                                .with(as(author))
                )
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message")
                        .value("Only valid JPEG, PNG and WEBP images are allowed"));

        // Text content dressed up as a JPEG is refused the same way.
        mockMvc.perform(
                        multipart("/api/reviews/{reviewId}/images", review.getId())
                                .file(new MockMultipartFile(
                                        "file",
                                        "fake.jpg",
                                        "image/jpeg",
                                        "not an image".getBytes()
                                ))
                                .with(as(author))
                )
                .andExpect(status().isBadRequest());

        assertThat(photoCount()).isZero();
        assertThat(fileCount(author)).isZero();
    }

    // ----------------------------------------------------------------- reads

    @Test
    void images_ShouldAppearInProductListMyReviewsAndAdminList() throws Exception {

        Long firstFile = fileIdOf(upload("one.jpg").get("images").get(0));
        JsonNode afterSecond = upload(png("two.png"));
        Long secondFile = fileIdOf(afterSecond.get("images").get(1));

        Review withoutPhotos = saveReview(stranger);

        // Product list, as a guest: the review with photos, in upload order.
        MvcResult productList = mockMvc.perform(
                        get("/api/reviews/product/{productId}", product.getId())
                                .with(anonymous())
                )
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andReturn();

        JsonNode mine = find(body(productList), review.getId());
        assertThat(mine.get("images")).hasSize(2);
        assertThat(mine.get("images").get(0).get("url").asText())
                .isEqualTo("/api/files/" + firstFile);
        assertThat(mine.get("images").get(1).get("url").asText())
                .isEqualTo("/api/files/" + secondFile);

        // A review without photos carries an empty list, not null.
        JsonNode other = find(body(productList), withoutPhotos.getId());
        assertThat(other.get("images").isArray()).isTrue();
        assertThat(other.get("images")).isEmpty();

        mockMvc.perform(get("/api/reviews/my").with(as(author)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].images.length()").value(2))
                .andExpect(jsonPath("$[0].images[0].url").value("/api/files/" + firstFile))
                .andExpect(jsonPath("$[0].images[1].url").value("/api/files/" + secondFile));

        MvcResult adminList = mockMvc.perform(get("/api/reviews/admin").with(as(admin)))
                .andExpect(status().isOk())
                .andReturn();

        JsonNode inAdminList = find(body(adminList), review.getId());
        assertThat(inAdminList.get("images")).hasSize(2);
        assertThat(inAdminList.get("images").get(0).get("url").asText())
                .isEqualTo("/api/files/" + firstFile);
        assertThat(find(body(adminList), withoutPhotos.getId()).get("images")).isEmpty();
    }

    @Test
    void updatingTheReview_ShouldKeepAndReturnItsPhotos() throws Exception {

        Long fileId = fileIdOf(upload("kept.jpg").get("images").get(0));

        mockMvc.perform(
                        org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                                .put("/api/reviews/{reviewId}", review.getId())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"rating\":4,\"comment\":\"Edited\"}")
                                .with(as(author))
                )
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rating").value(4))
                .andExpect(jsonPath("$.images.length()").value(1))
                .andExpect(jsonPath("$.images[0].url").value("/api/files/" + fileId));
    }

    // ----------------------------------------------------------- file access

    @Test
    void photoOfVisibleReview_ShouldBePublic() throws Exception {

        Long fileId = fileIdOf(upload("public.jpg").get("images").get(0));

        mockMvc.perform(get("/api/files/{fileId}", fileId).with(anonymous()))
                .andExpect(status().isOk())
                .andExpect(content().contentType("image/jpeg"))
                .andExpect(content().bytes(JPEG_BYTES));

        mockMvc.perform(get("/api/files/{fileId}", fileId).with(as(stranger)))
                .andExpect(status().isOk());
    }

    @Test
    void photoOfHiddenReview_ShouldOnlyBeReadableByAuthorAndAdmin() throws Exception {

        Long fileId = fileIdOf(upload("hidden.jpg").get("images").get(0));

        setHidden(true);

        mockMvc.perform(get("/api/files/{fileId}", fileId).with(anonymous()))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/files/{fileId}", fileId).with(as(stranger)))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/files/{fileId}/metadata", fileId).with(as(stranger)))
                .andExpect(status().isNotFound());

        mockMvc.perform(get("/api/files/{fileId}", fileId).with(as(author)))
                .andExpect(status().isOk())
                .andExpect(content().bytes(JPEG_BYTES));
        mockMvc.perform(get("/api/files/{fileId}", fileId).with(as(admin)))
                .andExpect(status().isOk());

        // The hidden review, photos included, is gone from the public list.
        mockMvc.perform(
                        get("/api/reviews/product/{productId}", product.getId())
                                .with(anonymous())
                )
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));

        // Publishing it again makes the photo public again.
        setHidden(false);

        mockMvc.perform(get("/api/files/{fileId}", fileId).with(anonymous()))
                .andExpect(status().isOk());
    }

    @Test
    void photoOnInactiveProduct_ShouldOnlyBeReadableByAuthorAndAdmin() throws Exception {

        Long fileId = fileIdOf(upload("inactive.jpg").get("images").get(0));

        product.setStatus(ProductStatus.INACTIVE);
        productRepository.saveAndFlush(product);

        mockMvc.perform(get("/api/files/{fileId}", fileId).with(anonymous()))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/files/{fileId}", fileId).with(as(stranger)))
                .andExpect(status().isNotFound());

        mockMvc.perform(get("/api/files/{fileId}", fileId).with(as(author)))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/files/{fileId}", fileId).with(as(admin)))
                .andExpect(status().isOk());
    }

    // ---------------------------------------------------------------- delete

    @Test
    void deletePhoto_ByAuthor_ShouldRemoveRowAndFileAndCloseTheGap() throws Exception {

        upload("one.jpg");
        upload("two.jpg");
        JsonNode images = upload("three.jpg").get("images");

        Long firstImage = images.get(0).get("id").asLong();
        Long firstFile = fileIdOf(images.get(0));
        Long secondImage = images.get(1).get("id").asLong();
        Long thirdImage = images.get(2).get("id").asLong();
        Path firstPath = storedPath(
                uploadedFileRepository.findById(firstFile).orElseThrow().getStoredName()
        );

        mockMvc.perform(
                        delete("/api/reviews/{reviewId}/images/{imageId}", review.getId(), firstImage)
                                .with(as(author))
                )
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(review.getId()))
                .andExpect(jsonPath("$.images.length()").value(2))
                .andExpect(jsonPath("$.images[0].id").value(secondImage))
                .andExpect(jsonPath("$.images[1].id").value(thirdImage));

        assertThat(reviewImageRepository.existsById(firstImage)).isFalse();
        assertThat(uploadedFileRepository.existsById(firstFile)).isFalse();
        assertThat(Files.exists(firstPath)).isFalse();
        assertThat(jdbc.queryForList(
                "SELECT position FROM review_images WHERE review_id = ? ORDER BY position",
                Integer.class,
                review.getId()
        )).containsExactly(0, 1);

        mockMvc.perform(get("/api/files/{fileId}", firstFile).with(as(author)))
                .andExpect(status().isNotFound());

        // There is room for a third photo again.
        assertThat(upload("again.jpg").get("images")).hasSize(3);
    }

    @Test
    void deletePhoto_ByAdmin_ShouldRemoveRowAndFile() throws Exception {

        JsonNode image = upload("moderated.jpg").get("images").get(0);
        Long fileId = fileIdOf(image);
        Path path = storedPath(
                uploadedFileRepository.findById(fileId).orElseThrow().getStoredName()
        );

        mockMvc.perform(
                        delete(
                                "/api/reviews/{reviewId}/images/{imageId}",
                                review.getId(),
                                image.get("id").asLong()
                        ).with(as(admin))
                )
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.images.length()").value(0));

        assertThat(photoCount()).isZero();
        assertThat(uploadedFileRepository.existsById(fileId)).isFalse();
        assertThat(Files.exists(path)).isFalse();
        assertThat(reviewRepository.existsById(review.getId())).isTrue();
    }

    @Test
    void deletePhoto_BySomeoneElseOrOfAnotherReview_ShouldChangeNothing() throws Exception {

        JsonNode image = upload("mine.jpg").get("images").get(0);
        Long imageId = image.get("id").asLong();
        Review theirs = saveReview(stranger);

        mockMvc.perform(
                        delete("/api/reviews/{reviewId}/images/{imageId}", review.getId(), imageId)
                                .with(as(stranger))
                )
                .andExpect(status().isForbidden());

        mockMvc.perform(
                        delete("/api/reviews/{reviewId}/images/{imageId}", review.getId(), imageId)
                                .with(anonymous())
                )
                .andExpect(status().isUnauthorized());

        // The photo cannot be reached through a review it does not belong to.
        mockMvc.perform(
                        delete("/api/reviews/{reviewId}/images/{imageId}", theirs.getId(), imageId)
                                .with(as(stranger))
                )
                .andExpect(status().isNotFound());

        assertThat(reviewImageRepository.existsById(imageId)).isTrue();
        assertThat(uploadedFileRepository.existsById(fileIdOf(image))).isTrue();
    }

    @Test
    void deletingTheReview_ByAuthor_ShouldRemovePhotosAndFiles() throws Exception {

        upload("one.jpg");
        JsonNode images = upload(png("two.png")).get("images");
        List<Long> fileIds = List.of(fileIdOf(images.get(0)), fileIdOf(images.get(1)));
        List<Path> paths = pathsOf(fileIds);

        mockMvc.perform(delete("/api/reviews/{reviewId}", review.getId()).with(as(author)))
                .andExpect(status().isNoContent());

        assertThat(reviewRepository.existsById(review.getId())).isFalse();
        assertThat(photoCount()).isZero();
        assertThat(uploadedFileRepository.findAllById(fileIds)).isEmpty();
        assertThat(paths).noneMatch(Files::exists);
    }

    @Test
    void deletingTheReview_ByAdmin_ShouldRemovePhotosAndFiles() throws Exception {

        JsonNode images = upload("one.jpg").get("images");
        List<Long> fileIds = List.of(fileIdOf(images.get(0)));
        List<Path> paths = pathsOf(fileIds);

        mockMvc.perform(delete("/api/reviews/admin/{reviewId}", review.getId()).with(as(admin)))
                .andExpect(status().isNoContent());

        assertThat(reviewRepository.existsById(review.getId())).isFalse();
        assertThat(photoCount()).isZero();
        assertThat(uploadedFileRepository.findAllById(fileIds)).isEmpty();
        assertThat(paths).noneMatch(Files::exists);
    }

    // --------------------------------------------------------------- helpers

    private JsonNode upload(String filename) throws Exception {
        return upload(jpeg(filename));
    }

    private JsonNode upload(MockMultipartFile file) throws Exception {
        MvcResult result = mockMvc.perform(
                        multipart("/api/reviews/{reviewId}/images", review.getId())
                                .file(file)
                                .with(as(author))
                )
                .andExpect(status().isOk())
                .andReturn();

        return body(result);
    }

    private void setHidden(boolean hidden) throws Exception {
        mockMvc.perform(
                        patch("/api/reviews/admin/{reviewId}/visibility", review.getId())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"hidden\":" + hidden + "}")
                                .with(as(admin))
                )
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hidden").value(hidden))
                .andExpect(jsonPath("$.images.length()").value(1));
    }

    private static MockMultipartFile jpeg(String filename) {
        return new MockMultipartFile("file", filename, "image/jpeg", JPEG_BYTES);
    }

    private static MockMultipartFile png(String filename) {
        return new MockMultipartFile("file", filename, "image/png", PNG_BYTES);
    }

    private RequestPostProcessor as(User user) {
        return user(user.getEmail()).roles(user.getRole().getName());
    }

    private JsonNode body(MvcResult result) throws Exception {
        return objectMapper.readTree(result.getResponse().getContentAsString());
    }

    private static JsonNode find(JsonNode reviews, Long reviewId) {
        for (JsonNode node : reviews) {
            if (node.get("id").asLong() == reviewId) {
                return node;
            }
        }
        throw new AssertionError("Review " + reviewId + " is not in the list");
    }

    private static Long fileIdOf(JsonNode image) {
        String url = image.get("url").asText();
        assertThat(url).startsWith("/api/files/");
        return Long.valueOf(url.substring("/api/files/".length()));
    }

    private long photoCount() {
        return jdbc.queryForObject(
                "SELECT COUNT(*) FROM review_images WHERE review_id = ?",
                Long.class,
                review.getId()
        );
    }

    private long fileCount(User uploader) {
        return jdbc.queryForObject(
                "SELECT COUNT(*) FROM uploaded_files WHERE uploaded_by = ?",
                Long.class,
                uploader.getId()
        );
    }

    private List<Path> pathsOf(List<Long> fileIds) {
        return uploadedFileRepository.findAllById(fileIds)
                .stream()
                .map(file -> storedPath(file.getStoredName()))
                .toList();
    }

    private Path storedPath(String storedName) {
        return Path.of(fileStorageProperties.uploadDir())
                .toAbsolutePath()
                .normalize()
                .resolve(storedName);
    }

    private Review saveReview(User reviewer) {
        return reviewRepository.saveAndFlush(
                Review.builder()
                        .user(reviewer)
                        .product(product)
                        .rating(5)
                        .comment("Review with photos")
                        .verifiedPurchase(true)
                        .build()
        );
    }

    private User saveUser(String roleName) {
        Role role = roleRepository.findByName(roleName)
                .orElseGet(() -> roleRepository.saveAndFlush(
                        Role.builder().name(roleName).build()
                ));

        String id = "rp" + UUID.randomUUID().toString().replace("-", "").substring(0, 20);

        User saved = userRepository.saveAndFlush(
                User.builder()
                        .firstName("Review")
                        .lastName("Photo")
                        .username(id)
                        .email(id + "@example.test")
                        .passwordHash("$2a$10$integration.test.password.hash")
                        .role(role)
                        .emailVerified(true)
                        .build()
        );

        userIds.add(saved.getId());
        return saved;
    }
}
