package com.omnia.backend.service.interfaces;

import com.omnia.backend.common.response.PagedResponse;
import com.omnia.backend.dto.request.ProductRequest;
import com.omnia.backend.dto.response.ProductResponse;
import com.omnia.backend.enums.ProductStatus;

import java.math.BigDecimal;

public interface ProductService {

    ProductResponse createProduct(
            ProductRequest request
    );

    ProductResponse getProductById(
            Long id
    );

    PagedResponse<ProductResponse> getAllProducts(
            int page,
            int size,
            String sortBy,
            String sortDir,
            String keyword,
            Long categoryId,
            Long organizationId,
            String brand,
            ProductStatus status,
            BigDecimal minPrice,
            BigDecimal maxPrice
    );

    /** Same as above, plus filters on category-specific listing fields. */
    default PagedResponse<ProductResponse> getAllProducts(
            int page,
            int size,
            String sortBy,
            String sortDir,
            String keyword,
            Long categoryId,
            Long organizationId,
            String brand,
            ProductStatus status,
            BigDecimal minPrice,
            BigDecimal maxPrice,
            java.util.List<com.omnia.backend.catalog.AttributeFilter> attributeFilters
    ) {
        if (attributeFilters != null && !attributeFilters.isEmpty()) {
            throw new UnsupportedOperationException("Attribute filters are not supported");
        }
        return getAllProducts(page, size, sortBy, sortDir, keyword, categoryId,
                organizationId, brand, status, minPrice, maxPrice);
    }

    /** Same as above, plus sizes: only products with one of these sizes in stock. */
    default PagedResponse<ProductResponse> getAllProducts(
            int page,
            int size,
            String sortBy,
            String sortDir,
            String keyword,
            Long categoryId,
            Long organizationId,
            String brand,
            ProductStatus status,
            BigDecimal minPrice,
            BigDecimal maxPrice,
            java.util.List<com.omnia.backend.catalog.AttributeFilter> attributeFilters,
            java.util.List<String> sizes
    ) {
        if (sizes != null && !sizes.isEmpty()) {
            throw new UnsupportedOperationException("Size filters are not supported");
        }
        return getAllProducts(page, size, sortBy, sortDir, keyword, categoryId,
                organizationId, brand, status, minPrice, maxPrice, attributeFilters);
    }

    /** Same as above, plus the general catalog filters (in stock, on sale, seller, rating …). */
    default PagedResponse<ProductResponse> getAllProducts(
            int page,
            int size,
            String sortBy,
            String sortDir,
            String keyword,
            Long categoryId,
            Long organizationId,
            String brand,
            ProductStatus status,
            BigDecimal minPrice,
            BigDecimal maxPrice,
            java.util.List<com.omnia.backend.catalog.AttributeFilter> attributeFilters,
            java.util.List<String> sizes,
            com.omnia.backend.catalog.CatalogFilters catalogFilters
    ) {
        if (catalogFilters != null && !catalogFilters.isEmpty()) {
            throw new UnsupportedOperationException("Catalog filters are not supported");
        }
        return getAllProducts(page, size, sortBy, sortDir, keyword, categoryId,
                organizationId, brand, status, minPrice, maxPrice, attributeFilters, sizes);
    }

    ProductResponse updateProduct(
            Long id,
            ProductRequest request
    );

    void deleteProduct(
            Long id
    );

    /**
     * Undo of the soft delete, for platform admins only: an INACTIVE product is ACTIVE again.
     * A product that is not INACTIVE is returned unchanged.
     */
    ProductResponse reactivateProduct(
            Long id
    );
}