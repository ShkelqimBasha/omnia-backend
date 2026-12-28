package com.omnia.backend.service.impl;

import com.omnia.backend.common.exception.ConflictException;
import com.omnia.backend.common.exception.ResourceNotFoundException;
import com.omnia.backend.dto.request.ProductImageRequest;
import com.omnia.backend.dto.response.ProductImageResponse;
import com.omnia.backend.catalog.ProductImageLimits;
import com.omnia.backend.entity.Product;
import com.omnia.backend.entity.ProductImage;
import com.omnia.backend.repository.ProductRepository;
import com.omnia.backend.security.service.OrganizationAccessService;
import com.omnia.backend.entity.UploadedFile;
import com.omnia.backend.mapper.ProductImageMapper;
import com.omnia.backend.repository.ProductImageRepository;
import com.omnia.backend.security.integration.IntegrationPrincipal;
import com.omnia.backend.security.integration.IntegrationScope;
import com.omnia.backend.service.interfaces.FileStorageService;
import com.omnia.backend.service.interfaces.ProductImageService;
import jakarta.persistence.EntityManager;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

/**
 * The photos of a product through the integration API. A picture is sent as a file, stored and
 * attached in one step; the caller never names a stored file, so it cannot attach anyone else's.
 * Storing and attaching go through the app's own services: the same file checks (a real JPEG, PNG
 * or WebP within the size limit), the same number of photos per listing, the first photo as cover.
 *
 * <p>Sending the same picture for the same product again adds nothing: the photo it already has
 * is returned, so a retried upload does not leave two copies.
 */
@Service
public class IntegrationProductImageService {

    public record ImageView(long id, String url, boolean cover, int position) {
    }

    public record Uploaded(boolean created, ImageView image) {
    }

    private final JdbcTemplate jdbc;
    private final EntityManager em;
    private final FileStorageService files;
    private final ProductImageService images;
    private final ProductImageRepository imageRepository;
    private final ProductRepository productRepository;
    private final OrganizationAccessService access;

    public IntegrationProductImageService(JdbcTemplate jdbc, EntityManager em, FileStorageService files,
                                          ProductImageService images, ProductImageRepository imageRepository,
                                          ProductRepository productRepository, OrganizationAccessService access) {
        this.productRepository = productRepository;
        this.access = access;
        this.jdbc = jdbc;
        this.em = em;
        this.files = files;
        this.images = images;
        this.imageRepository = imageRepository;
    }

    @Transactional
    public Uploaded upload(IntegrationPrincipal principal, String externalId, MultipartFile file) {
        principal.require(IntegrationScope.PRODUCTS_WRITE);
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("Send the picture as the form part \"file\"");
        }
        // Locked: two uploads of the same picture at once cannot both be added.
        long productId = product(principal, externalId, true);
        String checksum = sha256(file);
        List<ProductImage> same = em.createQuery("""
                        select i from ProductImage i
                         where i.product.id = :product and lower(i.uploadedFile.checksumSha256) = :checksum
                         order by i.id""", ProductImage.class)
                .setParameter("product", productId).setParameter("checksum", checksum).getResultList();
        if (!same.isEmpty()) {
            return new Uploaded(false, view(ProductImageMapper.toResponse(same.get(0))));
        }
        // Everything that can refuse the photo is checked before the file is written, so a
        // refused upload leaves nothing behind on disk.
        Product product = productRepository.findById(productId)
                .orElseThrow(() -> new ResourceNotFoundException("Product not found"));
        access.requireCanUpdateProduct(principal.organizationId(), product.getCategory().getId());
        int max = ProductImageLimits.maxFor(product.getCategory().getKind());
        if (imageRepository.countByProductId(productId) >= max) {
            throw new IllegalArgumentException("Të shumtën " + max + " foto për këtë listim");
        }
        UploadedFile stored = files.storeFile(file);
        ProductImageResponse added = images.addImage(productId,
                ProductImageRequest.builder().uploadedFileId(stored.getId()).isPrimary(false).build());
        em.flush();
        return new Uploaded(true, one(productId, added.getId()));
    }

    @Transactional(readOnly = true)
    public List<ImageView> list(IntegrationPrincipal principal, String externalId) {
        if (!principal.scopes().contains(IntegrationScope.STOCK_WRITE)) {
            principal.require(IntegrationScope.PRODUCTS_WRITE);
        }
        return all(product(principal, externalId, false));
    }

    /** The product's photo ids in the new order; the first becomes the cover. */
    @Transactional
    public List<ImageView> reorder(IntegrationPrincipal principal, String externalId, List<Long> imageIds) {
        principal.require(IntegrationScope.PRODUCTS_WRITE);
        long productId = product(principal, externalId, true);
        images.reorderImages(productId, imageIds);
        em.flush();
        return all(productId);
    }

    /** Takes the photo off the product. A photo of another product, or another shop's, is "not found". */
    @Transactional
    public void remove(IntegrationPrincipal principal, String externalId, long imageId) {
        principal.require(IntegrationScope.PRODUCTS_WRITE);
        long productId = product(principal, externalId, true);
        Integer own = jdbc.queryForObject("SELECT COUNT(*) FROM product_images WHERE id=? AND product_id=?",
                Integer.class, imageId, productId);
        if (own == null || own == 0) {
            throw new ResourceNotFoundException("Image not found");
        }
        Long fileId = jdbc.queryForObject("SELECT uploaded_file_id FROM product_images WHERE id=?", Long.class, imageId);
        images.deleteImage(imageId);
        em.flush();
        // A picture this API stored (it has no uploader) goes with its photo, unless something
        // else still shows it. A person's own file stays theirs.
        if (fileId != null) {
            Integer mine = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM uploaded_files WHERE id=? AND uploaded_by IS NULL", Integer.class, fileId);
            Integer used = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM product_images WHERE uploaded_file_id=?", Integer.class, fileId);
            if (mine != null && mine == 1 && used != null && used == 0) {
                files.deleteFile(fileId);
            }
        }
    }

    /** The id of the token's shop's product with this external id; removed products cannot be changed. */
    private long product(IntegrationPrincipal principal, String externalId, boolean forChange) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, status FROM products WHERE organization_id=? AND external_id=?"
                        + (forChange ? " FOR UPDATE" : ""), principal.organizationId(), externalId);
        if (rows.isEmpty()) {
            throw new ResourceNotFoundException("Product not found");
        }
        if (forChange && "INACTIVE".equals(rows.get(0).get("status"))) {
            throw new ConflictException("This product was removed in Omnia and its photos cannot be changed");
        }
        return ((Number) rows.get(0).get("id")).longValue();
    }

    private List<ImageView> all(long productId) {
        return imageRepository.findByProductIdOrderByIsPrimaryDescSortOrderAscIdAsc(productId).stream()
                .map(ProductImageMapper::toResponse).map(IntegrationProductImageService::view).toList();
    }

    private ImageView one(long productId, Long imageId) {
        return all(productId).stream().filter(image -> imageId != null && image.id() == imageId).findFirst()
                .orElseThrow(() -> new ResourceNotFoundException("Image not found"));
    }

    private static ImageView view(ProductImageResponse image) {
        return new ImageView(image.getId(), image.getImageUrl(), Boolean.TRUE.equals(image.getIsPrimary()),
                image.getSortOrder() == null ? 0 : image.getSortOrder());
    }

    private static String sha256(MultipartFile file) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(file.getBytes()));
        } catch (IOException unreadable) {
            throw new IllegalArgumentException("The picture could not be read");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
