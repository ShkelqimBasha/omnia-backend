package com.omnia.backend.service.impl;

import com.omnia.backend.catalog.ProductSizes;
import com.omnia.backend.common.exception.ConflictException;
import com.omnia.backend.common.exception.ResourceNotFoundException;
import com.omnia.backend.dto.request.ProductRequest;
import com.omnia.backend.dto.response.ProductResponse;
import com.omnia.backend.entity.Product;
import com.omnia.backend.entity.ProductVariant;
import com.omnia.backend.enums.CategoryKind;
import com.omnia.backend.mapper.ProductMapper;
import com.omnia.backend.repository.CategoryRepository;
import com.omnia.backend.repository.ProductRepository;
import com.omnia.backend.security.integration.IntegrationPrincipal;
import com.omnia.backend.security.integration.IntegrationScope;
import com.omnia.backend.service.interfaces.ProductService;
import jakarta.persistence.EntityManager;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Products through the integration API. An outside system names each product by its own identifier
 * (the external id) and sends the whole product: the first time creates it, every later time
 * updates it, so a repeated or retried request never makes a second product.
 *
 * <p>Creating and updating go through {@link ProductService}, so every rule of the app applies
 * unchanged (the shop's categories, required fields, prices and currencies, sizes and colours, the
 * private seller's product limit).
 *
 * <p>Stock: the stock sent here is used only when the product, or a size, is new. For what already
 * exists the stored stock stays as it is, because Omnia sells from it and a full product update
 * would overwrite a sale it has not seen. Stock is changed through the stock endpoint.
 */
@Service
public class IntegrationProductService {

    public static final int MAX_PAGE_SIZE = 100;

    private static final Pattern EXTERNAL_ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._:-]{0,99}");

    public record SizeView(long id, String value, String color, int stock) {
    }

    public record ProductView(long id, String externalId, String name, String status, Long categoryId,
                              String categoryKind, boolean priceOnRequest, String priceCurrency, BigDecimal price,
                              BigDecimal discountPrice, BigDecimal priceLek, BigDecimal discountPriceLek, int stock,
                              List<SizeView> sizes, String updatedAt) {
    }

    public record Upserted(boolean created, ProductView product) {
    }

    /** One size of a product with sizes; {@code color} only for a product with colours. */
    public record SizeStockRequest(String value, String color, Integer stock, Integer expectedStock) {
    }

    /**
     * New stock. A product without sizes: {@code stock} and {@code expectedStock}. A product with
     * sizes: {@code sizes}, only the ones to change. {@code force} skips the expected values.
     */
    public record StockRequest(Integer stock, Integer expectedStock, List<SizeStockRequest> sizes, Boolean force) {
    }

    /** {@code applied} false: an expected value was wrong, nothing changed, {@code product} is as stored. */
    public record StockResult(boolean applied, ProductView product) {
    }

    public record ProductPage(List<ProductView> items, int page, int size, long total) {
    }

    private final JdbcTemplate jdbc;
    private final EntityManager em;
    private final ProductService products;
    private final ProductRepository productRepository;
    private final CategoryRepository categories;
    private final ProductMapper mapper;
    private final NotificationWriter notifications;

    public IntegrationProductService(JdbcTemplate jdbc, EntityManager em, ProductService products,
                                     ProductRepository productRepository, CategoryRepository categories,
                                     ProductMapper mapper, NotificationWriter notifications) {
        this.notifications = notifications;
        this.jdbc = jdbc;
        this.em = em;
        this.products = products;
        this.productRepository = productRepository;
        this.categories = categories;
        this.mapper = mapper;
    }

    @Transactional
    public Upserted upsert(IntegrationPrincipal principal, String externalId, ProductRequest request) {
        principal.require(IntegrationScope.PRODUCTS_WRITE);
        requireExternalId(externalId);
        long shop = principal.organizationId();
        // One upsert per shop at a time: two requests for the same new external id cannot both create.
        lockShop(shop);
        List<Map<String, Object>> existing = jdbc.queryForList(
                "SELECT id, status FROM products WHERE organization_id=? AND external_id=? FOR UPDATE",
                shop, externalId);
        // The shop is the token's. Whatever shop the body names is ignored.
        request.setOrganizationId(shop);

        if (existing.isEmpty()) {
            ProductResponse created = products.createProduct(request);
            em.flush();
            jdbc.update("UPDATE products SET external_id=? WHERE id=? AND organization_id=?", externalId,
                    created.getId(), shop);
            return new Upserted(true, view(created.getId()));
        }

        long id = ((Number) existing.get(0).get("id")).longValue();
        if ("INACTIVE".equals(existing.get(0).get("status"))) {
            throw new ConflictException("This product was removed in Omnia and cannot be updated");
        }
        Product product = productRepository.findByIdForUpdate(id)
                .orElseThrow(() -> new ResourceNotFoundException("Product not found"));
        keepStoredStock(product, request);
        products.updateProduct(id, request);
        em.flush();
        return new Upserted(false, view(id));
    }

    /**
     * Sets stock, checked against what the caller believes it is now. The product row is locked
     * the way checkout locks it, so a sale and this write never interleave: either the sale came
     * first and the expected value no longer matches (nothing is written, the caller sees the real
     * stock and decides again), or this write came first and the sale sees the new stock.
     * All of a request is applied or none of it.
     */
    @Transactional
    public StockResult setStock(IntegrationPrincipal principal, String externalId, StockRequest request) {
        principal.require(IntegrationScope.STOCK_WRITE);
        requireExternalId(externalId);
        if (request == null) {
            throw new IllegalArgumentException("A stock request is required");
        }
        long shop = principal.organizationId();
        List<Long> ids = jdbc.queryForList("SELECT id FROM products WHERE organization_id=? AND external_id=?",
                Long.class, shop, externalId);
        if (ids.isEmpty()) {
            throw new ResourceNotFoundException("Product not found");
        }
        long id = ids.get(0);
        Product product = productRepository.findByIdForUpdate(id)
                .orElseThrow(() -> new ResourceNotFoundException("Product not found"));
        if (product.getOrganization() == null || !java.util.Objects.equals(product.getOrganization().getId(), shop)) {
            throw new ResourceNotFoundException("Product not found");
        }
        if (product.getStatus() == com.omnia.backend.enums.ProductStatus.INACTIVE) {
            throw new ConflictException("This product was removed in Omnia and its stock cannot be changed");
        }
        boolean force = Boolean.TRUE.equals(request.force());
        Integer before = product.getStock();
        List<ProductVariant> listed = ProductSizes.listedSizesOf(product);

        if (listed.isEmpty()) {
            if (request.sizes() != null && !request.sizes().isEmpty()) {
                throw new IllegalArgumentException("This product has no sizes: send \"stock\"");
            }
            requireQuantity(request.stock(), "stock");
            requireExpected(request.expectedStock(), force);
            if (!force && !request.expectedStock().equals(before == null ? 0 : before)) {
                return new StockResult(false, view(id));
            }
            product.setStock(request.stock());
        } else {
            if (request.stock() != null || request.expectedStock() != null) {
                throw new IllegalArgumentException("This product has sizes: send the stock of each size in \"sizes\"");
            }
            if (request.sizes() == null || request.sizes().isEmpty()) {
                throw new IllegalArgumentException("Send at least one size in \"sizes\"");
            }
            CategoryKind kind = com.omnia.backend.catalog.ListingRules.kindOf(product);
            Map<String, ProductVariant> byKey = new HashMap<>();
            for (ProductVariant size : listed) {
                byKey.put(size.getVariantValue() + "|" + ProductSizes.colorKey(size.getColor()), size);
            }
            Map<ProductVariant, Integer> changes = new java.util.LinkedHashMap<>();
            boolean matches = true;
            for (SizeStockRequest sent : request.sizes()) {
                if (sent == null) {
                    throw new IllegalArgumentException("A size cannot be empty");
                }
                ProductVariant size = byKey.get(
                        ProductSizes.normalizeValue(kind, sent.value()) + "|" + ProductSizes.colorKey(sent.color()));
                if (size == null) {
                    throw new IllegalArgumentException("This product has no size " + sent.value()
                            + (sent.color() == null || sent.color().isBlank() ? "" : " in the colour " + sent.color()));
                }
                if (changes.containsKey(size)) {
                    throw new IllegalArgumentException("The size " + sent.value() + " is sent twice");
                }
                requireQuantity(sent.stock(), "stock");
                requireExpected(sent.expectedStock(), force);
                if (!force && !sent.expectedStock().equals(size.getStock() == null ? 0 : size.getStock())) {
                    matches = false;
                }
                changes.put(size, sent.stock());
            }
            if (!matches) {
                return new StockResult(false, view(id));
            }
            changes.forEach(ProductVariant::setStock);
            com.omnia.backend.catalog.SizeStock.syncProductStock(product);
        }

        productRepository.save(product);
        em.flush();
        if (!java.util.Objects.equals(before, product.getStock())) {
            notifications.low(product, java.util.UUID.randomUUID().toString());
        }
        return new StockResult(true, view(id));
    }

    private static void requireQuantity(Integer quantity, String field) {
        if (quantity == null || quantity < 0 || quantity > ProductSizes.MAX_STOCK) {
            throw new IllegalArgumentException("\"" + field + "\" must be between 0 and " + ProductSizes.MAX_STOCK);
        }
    }

    private static void requireExpected(Integer expected, boolean force) {
        if (force) {
            return;
        }
        if (expected == null) {
            throw new IllegalArgumentException("Send \"expectedStock\", the stock you believe Omnia has now, "
                    + "or \"force\": true to set the stock whatever it is");
        }
        requireQuantity(expected, "expectedStock");
    }

    @Transactional(readOnly = true)
    public ProductView get(IntegrationPrincipal principal, String externalId) {
        requireRead(principal);
        requireExternalId(externalId);
        List<Long> ids = jdbc.queryForList("SELECT id FROM products WHERE organization_id=? AND external_id=?",
                Long.class, principal.organizationId(), externalId);
        if (ids.isEmpty()) {
            throw new ResourceNotFoundException("Product not found");
        }
        return view(ids.get(0));
    }

    /**
     * The shop's products, oldest first, removed ones included. {@code linked}: true for those with
     * an external id, false for those without, null for all.
     */
    @Transactional(readOnly = true)
    public ProductPage list(IntegrationPrincipal principal, int page, int size, Boolean linked) {
        requireRead(principal);
        if (page < 0 || page > 100_000) {
            throw new IllegalArgumentException("page must be between 0 and 100000");
        }
        if (size < 1 || size > MAX_PAGE_SIZE) {
            throw new IllegalArgumentException("size must be between 1 and " + MAX_PAGE_SIZE);
        }
        String where = " FROM products WHERE organization_id=?"
                + (linked == null ? "" : linked ? " AND external_id IS NOT NULL" : " AND external_id IS NULL");
        long shop = principal.organizationId();
        Long total = jdbc.queryForObject("SELECT COUNT(*)" + where, Long.class, shop);
        List<Long> ids = jdbc.queryForList("SELECT id" + where + " ORDER BY id LIMIT ? OFFSET ?", Long.class, shop,
                size, (long) page * size);
        List<ProductView> items = new ArrayList<>();
        for (Long id : ids) {
            items.add(view(id));
        }
        return new ProductPage(items, page, size, total == null ? 0 : total);
    }

    /**
     * Gives an existing product of the shop (made in the app or on the website) its external id, so
     * the outside system can take it over without creating a copy. A product keeps the id it has.
     */
    @Transactional
    public ProductView link(IntegrationPrincipal principal, long productId, String externalId) {
        principal.require(IntegrationScope.PRODUCTS_WRITE);
        requireExternalId(externalId);
        long shop = principal.organizationId();
        lockShop(shop);
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT external_id FROM products WHERE id=? AND organization_id=? FOR UPDATE", productId, shop);
        if (rows.isEmpty()) {
            throw new ResourceNotFoundException("Product not found");
        }
        Object current = rows.get(0).get("external_id");
        if (externalId.equals(current)) {
            return view(productId);
        }
        if (current != null) {
            throw new ConflictException("This product already has another external id");
        }
        Integer taken = jdbc.queryForObject(
                "SELECT COUNT(*) FROM products WHERE organization_id=? AND external_id=?", Integer.class, shop,
                externalId);
        if (taken != null && taken > 0) {
            throw new ConflictException("This external id belongs to another product");
        }
        jdbc.update("UPDATE products SET external_id=? WHERE id=? AND organization_id=?", externalId, productId,
                shop);
        return view(productId);
    }

    /**
     * Makes an update leave stock alone: the product's stock, and the stock of every size it
     * already has, are replaced in the request by the stored values (read under the product's row
     * lock, which checkout takes too). A size that is new keeps the stock that was sent.
     */
    private void keepStoredStock(Product product, ProductRequest request) {
        request.setStock(product.getStock());
        List<ProductVariant> current = ProductSizes.sizesOf(product);
        if (request.getSizes() == null || current.isEmpty() || request.getCategoryId() == null) {
            return;
        }
        CategoryKind kind = categories.findById(request.getCategoryId())
                .map(category -> CategoryKind.fromNullable(category.getKind())).orElse(null);
        if (kind == null) {
            return;
        }
        Map<String, Integer> stored = new HashMap<>();
        for (ProductVariant size : current) {
            stored.put(size.getVariantValue() + "|" + ProductSizes.colorKey(size.getColor()), size.getStock());
        }
        for (ProductRequest.SizeRequest size : request.getSizes()) {
            if (size == null) {
                continue;
            }
            String key;
            try {
                key = ProductSizes.normalizeValue(kind, size.getValue()) + "|" + ProductSizes.colorKey(size.getColor());
            } catch (IllegalArgumentException invalid) {
                continue; // the product service reports it
            }
            Integer now = stored.get(key);
            if (now != null) {
                size.setStock(now);
            }
        }
    }

    /** Reading products: a token that may write products or stock. */
    private static void requireRead(IntegrationPrincipal principal) {
        if (!principal.scopes().contains(IntegrationScope.STOCK_WRITE)) {
            principal.require(IntegrationScope.PRODUCTS_WRITE);
        }
    }

    private void lockShop(long shop) {
        jdbc.queryForList("SELECT id FROM organizations WHERE id=? FOR UPDATE", Long.class, shop);
    }

    private static void requireExternalId(String externalId) {
        if (externalId == null || !EXTERNAL_ID.matcher(externalId).matches()) {
            throw new IllegalArgumentException("The external id must be 1 to 100 characters: letters, digits and "
                    + ". _ : - , starting with a letter or a digit");
        }
    }

    private ProductView view(long id) {
        Product product = productRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Product not found"));
        ProductResponse r = mapper.toResponse(product);
        // What the database holds now: updated_at is set by it, external_id is not on the entity.
        Map<String, Object> row = jdbc.queryForMap("SELECT external_id, status, stock, updated_at FROM products WHERE id=?", id);
        Timestamp updated = (Timestamp) row.get("updated_at");
        List<SizeView> sizes = r.getSizes() == null ? List.of() : r.getSizes().stream()
                .map(size -> new SizeView(size.getId(), size.getValue(), size.getColor(),
                        size.getStock() == null ? 0 : size.getStock()))
                .toList();
        return new ProductView(id, (String) row.get("external_id"), r.getName(), (String) row.get("status"),
                r.getCategoryId(), r.getCategoryKind(), r.isPriceOnRequest(), r.getPriceCurrency(), r.getPrice(),
                r.getDiscountPrice(), r.getPriceLek(), r.getDiscountPriceLek(), ((Number) row.get("stock")).intValue(),
                sizes, updated == null ? null : updated.toLocalDateTime().toString());
    }
}
