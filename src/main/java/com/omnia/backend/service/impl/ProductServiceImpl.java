package com.omnia.backend.service.impl;

import com.omnia.backend.common.exception.ResourceNotFoundException;
import com.omnia.backend.common.response.PagedResponse;
import com.omnia.backend.dto.request.ProductRequest;
import com.omnia.backend.dto.response.ProductResponse;
import com.omnia.backend.entity.Category;
import com.omnia.backend.entity.Organization;
import com.omnia.backend.entity.Product;
import com.omnia.backend.entity.User;
import com.omnia.backend.enums.ProductStatus;
import com.omnia.backend.mapper.ProductMapper;
import com.omnia.backend.repository.CategoryRepository;
import com.omnia.backend.repository.OrganizationRepository;
import com.omnia.backend.repository.ProductRepository;
import com.omnia.backend.security.service.CurrentUserService;
import com.omnia.backend.security.service.OrganizationAccessService;
import com.omnia.backend.service.interfaces.ProductService;
import com.omnia.backend.specification.ProductSpecification;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.domain.*;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

@Service
public class ProductServiceImpl
        implements ProductService {
    @org.springframework.beans.factory.annotation.Autowired
    private NotificationWriter notificationWriter;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.omnia.backend.catalog.CatalogSettings catalogSettings;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private ExchangeRates exchangeRates;

    private ProductSizeWriter sizeWriter;

    @org.springframework.beans.factory.annotation.Autowired
    public void setSizeWriter(ProductSizeWriter sizeWriter) {
        this.sizeWriter = sizeWriter;
    }


    private ProductColorWriter colorWriter;

    @org.springframework.beans.factory.annotation.Autowired
    public void setColorWriter(ProductColorWriter colorWriter) {
        this.colorWriter = colorWriter;
    }

    private static final int MAX_PAGE_SIZE = 100;

    /** Time zone of the dates in product_daily_stats (see ProductActivityCounter). */
    private static final java.time.ZoneId TIRANA = java.time.ZoneId.of("Europe/Tirane");

    private ProductRatings productRatings;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setProductRatings(ProductRatings productRatings) {
        this.productRatings = productRatings;
    }

    private static final List<String>
            ALLOWED_SORT_FIELDS =
            List.of(
                    "id",
                    "name",
                    "brand",
                    "price",
                    "discountPrice",
                    "stock",
                    "status",
                    "createdAt",
                    "updatedAt"
            );

    private final ProductRepository productRepository;

    private final CategoryRepository categoryRepository;

    private final OrganizationRepository
            organizationRepository;

    private final ProductMapper productMapper;

    private final OrganizationAccessService accessService;

    private final CurrentUserService currentUserService;

    public ProductServiceImpl(
            ProductRepository productRepository,
            CategoryRepository categoryRepository,
            OrganizationRepository organizationRepository,
            ProductMapper productMapper,
            OrganizationAccessService accessService,
            CurrentUserService currentUserService
    ) {
        this.productRepository = productRepository;
        this.categoryRepository = categoryRepository;
        this.organizationRepository =
                organizationRepository;
        this.productMapper = productMapper;
        this.accessService = accessService;
        this.currentUserService = currentUserService;
    }

    @Override
    @Transactional
    public ProductResponse createProduct(
            ProductRequest request
    ) {
        Category category =
                findCategory(request.getCategoryId());
        requireActiveCategory(category);

        User currentUser =
                currentUserService
                        .findCurrentUser()
                        .orElse(null);

        Organization organization =
                findRequestedOrganization(
                        request.getOrganizationId()
                );

        if (organization == null) {
            /*
             * Compatibility for old products while the
             * Android application is being migrated.
             */
            currentUserService.requirePlatformAdmin();
        } else if (!isPlatformAdministrator(
                currentUser
        )) {
            accessService.requireCanCreateProduct(
                    organization.getId(),
                    category.getId()
            );
            requirePrivateSellerRoom(organization);
        }

        com.omnia.backend.enums.CategoryKind kind =
                com.omnia.backend.enums.CategoryKind.fromNullable(category.getKind());
        List<com.omnia.backend.catalog.ProductSizes.ColorInput> colors =
                com.omnia.backend.catalog.ProductSizes.normalizeColors(kind, colorInputs(request));
        if (!colors.isEmpty()) {
            if (request.getSizes() == null) {
                throw new IllegalArgumentException(SIZES_NEEDED_WITH_COLORS);
            }
            if (colors.stream().anyMatch(color -> color.imageId() != null)) {
                throw new IllegalArgumentException(
                        "Fotoja e një ngjyre zgjidhet pasi të ngarkohen fotot e produktit");
            }
        }
        // With colours the listing field "color" is written by the server (see withColorAttribute).
        com.omnia.backend.catalog.ListingRules.NormalizedListing listing =
                com.omnia.backend.catalog.ListingRules.normalize(
                        kind,
                        colors.isEmpty() ? request.getAttributes() : withoutColor(request.getAttributes()),
                        request.getBrand());
        List<com.omnia.backend.catalog.ProductSizes.SizeInput> sizes =
                com.omnia.backend.catalog.ProductSizes.normalize(kind, sizeInputs(request), colors);
        if (sizes.isEmpty()) {
            requireStock(request);
        }
        java.util.List<String> missing = new java.util.ArrayList<>(
                com.omnia.backend.catalog.ProductRequirements.always(
                        kind, request.getDescription(), listing.attributes()));
        missing.addAll(com.omnia.backend.catalog.ProductRequirements.onCreate(kind, request.getStock(), sizes));
        com.omnia.backend.catalog.ProductRequirements.require(missing);

        PriceTerms terms = priceTerms(request, null);
        Product product =
                Product.builder()
                        .name(request.getName())
                        .description(
                                request.getDescription()
                        )
                        .brand(listing.brand())
                        .attributes(colors.isEmpty() ? listing.attributes()
                                : withColorAttribute(listing.attributes(), colors.stream()
                                        .map(com.omnia.backend.catalog.ProductSizes.ColorInput::name).toList()))
                        .saleMode(com.omnia.backend.catalog.ListingRules.resolveSaleMode(
                                kind, request.getSaleMode(), carOnline()))
                        .priceOnRequest(onRequest(request))
                        .price(terms.price())
                        .discountPrice(terms.discountPrice())
                        .priceCurrency(terms.currency())
                        .priceLek(terms.priceLek())
                        .discountPriceLek(terms.discountPriceLek())
                        .stock(sizes.isEmpty() ? request.getStock() : 0)
                        .category(category)
                        .organization(organization)
                        .createdBy(currentUser)
                        .status(ProductStatus.ACTIVE)
                        .build();

        Product savedProduct =
                productRepository.save(product);
        if (!colors.isEmpty()) {
            colorWriter().replace(savedProduct, colors);
        }
        if (!sizes.isEmpty()) {
            sizeWriter().replace(savedProduct, sizes);
        }

        if (notificationWriter != null) notificationWriter.low(savedProduct, "create");
        return productMapper.toResponse(savedProduct);
    }

    @Override
    @Transactional(readOnly = true)
    public ProductResponse getProductById(Long id) {

        ProductResponse response = productMapper.toResponse(
                findVisibleProduct(id)
        );
        if (productRatings != null) {
            productRatings.fill(List.of(response));
        }
        return response;
    }

    @Override
    @Transactional(readOnly = true)
    public PagedResponse<ProductResponse> getAllProducts(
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
    ) {
        return getAllProducts(page, size, sortBy, sortDir, keyword, categoryId,
                organizationId, brand, status, minPrice, maxPrice, List.of());
    }

    @Override
    @Transactional(readOnly = true)
    public PagedResponse<ProductResponse> getAllProducts(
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
            List<com.omnia.backend.catalog.AttributeFilter> attributeFilters
    ) {
        return getAllProducts(page, size, sortBy, sortDir, keyword, categoryId,
                organizationId, brand, status, minPrice, maxPrice, attributeFilters, List.of());
    }

    @Override
    @Transactional(readOnly = true)
    public PagedResponse<ProductResponse> getAllProducts(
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
            List<com.omnia.backend.catalog.AttributeFilter> attributeFilters,
            List<String> sizes
    ) {
        return getAllProducts(page, size, sortBy, sortDir, keyword, categoryId, organizationId,
                brand, status, minPrice, maxPrice, attributeFilters, sizes,
                com.omnia.backend.catalog.CatalogFilters.NONE);
    }

    @Override
    @Transactional(readOnly = true)
    public PagedResponse<ProductResponse> getAllProducts(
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
            List<com.omnia.backend.catalog.AttributeFilter> attributeFilters,
            List<String> sizes,
            com.omnia.backend.catalog.CatalogFilters catalogFilters
    ) {
        validatePagination(page, size);
        validatePriceRange(minPrice, maxPrice);

        if (organizationId != null
                && organizationId <= 0) {
            throw new IllegalArgumentException(
                    "Organization id must be positive"
            );
        }

        Sort.Direction direction = resolveSortDirection(sortDir);
        java.util.Optional<com.omnia.backend.catalog.CatalogSort> catalogSort =
                com.omnia.backend.catalog.CatalogSort.fromKey(sortBy);

        // Catalog sorts order by subqueries inside the specification; the Pageable stays unsorted.
        Pageable pageable = catalogSort.isPresent()
                ? PageRequest.of(page, size)
                : PageRequest.of(
                        page,
                        size,
                        priceLast(Sort.by(
                                direction,
                                resolveSortField(sortBy)
                        ))
                );

        java.time.LocalDateTime now = java.time.LocalDateTime.now();

        // Hidden products are listed only for their own company's members and platform admins.
        boolean seesHidden = accessService.canSeeHiddenProducts(organizationId);
        // Products without a price: for those same managers, and for clients that can show them.
        boolean seesPriceOnRequest = seesHidden
                || com.omnia.backend.catalog.PriceOnRequest.clientKnows();

        Page<ProductResponse> productPage =
                productRepository
                        .findAll(
                                ProductSpecification
                                        .filterProducts(
                                                keyword,
                                                categoryId,
                                                organizationId,
                                                brand,
                                                status,
                                                minPrice,
                                                maxPrice
                                        ).and(ProductSpecification
                                        .hasAttributes(attributeFilters))
                                        .and(ProductSpecification
                                        .hasAnySize(sizes))
                                        .and(seesHidden ? Specification.unrestricted() : ProductSpecification.notHidden())
                                        .and(seesPriceOnRequest ? Specification.unrestricted()
                                                : ProductSpecification.notPriceOnRequest())
                                        .and(ProductSpecification.catalogFilters(
                                                catalogFilters,
                                                com.omnia.backend.catalog.CatalogSettings
                                                        .carOnline(catalogSettings),
                                                now,
                                                // Read only for the filter that needs it.
                                                catalogFilters != null && catalogFilters.freeShipping()
                                                        ? ExchangeRates.lekRate(exchangeRates) : null))
                                        .and(ProductSpecification.sortedBy(
                                                catalogSort.orElse(null),
                                                keyword,
                                                java.time.LocalDate.now(TIRANA))),
                                pageable
                        )
                        .map(productMapper::toResponse);

        if (productRatings != null) {
            productRatings.fill(productPage.getContent());
        }
        return PagedResponse.from(productPage);
    }

    @Override
    @Transactional
    public ProductResponse updateProduct(
            Long id,
            ProductRequest request
    ) {
        Product product = findProduct(id);

        Category targetCategory =
                findCategory(request.getCategoryId());

        Organization currentOrganization =
                product.getOrganization();

        Organization targetOrganization =
                request.getOrganizationId() == null
                        ? currentOrganization
                        : findRequestedOrganization(
                        request.getOrganizationId()
                );

        User currentUser =
                currentUserService
                        .findCurrentUser()
                        .orElse(null);

        boolean platformAdministrator =
                isPlatformAdministrator(currentUser);

        if (!platformAdministrator) {
            requireOrganizationOwnedProduct(
                    currentOrganization
            );

            if (!sameOrganization(
                    currentOrganization,
                    targetOrganization
            )) {
                throw new AccessDeniedException(
                        "Organization administrators cannot "
                                + "transfer products to another "
                                + "organization"
                );
            }

            accessService.requireCanUpdateProduct(
                    currentOrganization.getId(),
                    product.getCategory().getId()
            );

            if (!Objects.equals(
                    product.getCategory().getId(),
                    targetCategory.getId()
            )) {
                accessService.requireCanCreateProduct(
                        currentOrganization.getId(),
                        targetCategory.getId()
                );
            }
        } else if (targetOrganization != null
                && !targetOrganization.isActive()) {
            throw new IllegalArgumentException(
                    "Organization is not active"
            );
        }

        if (!Objects.equals(
                product.getCategory().getId(),
                targetCategory.getId()
        )) {
            requireActiveCategory(targetCategory);
        }

        com.omnia.backend.enums.CategoryKind targetKind =
                com.omnia.backend.enums.CategoryKind.fromNullable(targetCategory.getKind());
        boolean sameCategory = Objects.equals(
                product.getCategory().getId(), targetCategory.getId());
        /*
         * Older clients do not send attributes or a sale mode: keep the
         * stored ones instead of wiping them.
         */
        java.util.Map<String, Object> rawAttributes =
                request.getAttributes() == null && sameCategory
                        ? product.getAttributes()
                        : request.getAttributes();
        String requestedSaleMode =
                request.getSaleMode() == null && sameCategory && product.getSaleMode() != null
                        ? product.getSaleMode().name()
                        : request.getSaleMode();
        /*
         * With colours the listing field "color" holds their names and is
         * written by the server below; whatever is stored or sent for it is
         * left out here. When this request removes the colours, the text the
         * server wrote for them goes too.
         */
        boolean hadColors = com.omnia.backend.catalog.ProductSizes.hasColors(product);
        boolean willHaveColors = request.getColors() != null
                ? !request.getColors().isEmpty()
                : hadColors && com.omnia.backend.catalog.ProductSizes.supportsSizes(targetKind);
        if (willHaveColors
                || (hadColors && rawAttributes != null
                && colorAttributeOf(product).equals(rawAttributes.get(COLOR_FIELD)))) {
            rawAttributes = withoutColor(rawAttributes);
        }
        com.omnia.backend.catalog.ListingRules.NormalizedListing listing =
                com.omnia.backend.catalog.ListingRules.normalize(
                        targetKind, rawAttributes, request.getBrand());
        com.omnia.backend.catalog.ProductRequirements.require(
                com.omnia.backend.catalog.ProductRequirements.always(
                        targetKind, request.getDescription(), listing.attributes()));

        product.setName(request.getName());
        product.setDescription(
                request.getDescription()
        );
        product.setBrand(listing.brand());
        product.setAttributes(listing.attributes());
        product.setSaleMode(com.omnia.backend.catalog.ListingRules.resolveSaleMode(
                targetKind, requestedSaleMode, carOnline()));
        BigDecimal previousBuyerPrice = buyerPrice(product);
        boolean wasOnRequest = product.isPriceOnRequest();
        PriceTerms terms = priceTerms(request, product);
        product.setPriceOnRequest(onRequest(request));
        product.setPrice(terms.price());
        product.setDiscountPrice(terms.discountPrice());
        product.setPriceCurrency(terms.currency());
        product.setPriceLek(terms.priceLek());
        product.setDiscountPriceLek(terms.discountPriceLek());
        Integer notificationPreviousStock = product.getStock();
        com.omnia.backend.enums.CategoryKind previousKind =
                com.omnia.backend.catalog.ListingRules.kindOf(product);
        SizePlan plan = sizesForUpdate(product, previousKind, targetKind, request);
        List<com.omnia.backend.catalog.ProductSizes.SizeInput> sizes = plan.sizes();
        if (sizes != null && sizes.isEmpty()) {
            requireStock(request);
        }
        product.setCategory(targetCategory);
        product.setOrganization(targetOrganization);
        if (sizes != null || plan.colors() != null) {
            // Sizes change: hold the product row like checkout does while stock moves.
            productRepository.findByIdForUpdate(product.getId());
        }
        if (plan.colors() != null) {
            colorWriter().replace(product, plan.colors());
        }
        if (sizes != null) {
            sizeWriter().replace(product, sizes);
        }
        if (com.omnia.backend.catalog.ProductSizes.hasColors(product)) {
            product.setAttributes(withColorAttribute(product.getAttributes(),
                    com.omnia.backend.catalog.ProductSizes.colorsOf(product).stream()
                            .map(com.omnia.backend.entity.ProductColor::getName).toList()));
        }
        if (com.omnia.backend.catalog.ProductSizes.sizesOf(product).isEmpty()) {
            requireStock(request);
            product.setStock(request.getStock());
        } else {
            // Product stock is the sum of its sizes; a stock sent by the client is ignored.
            com.omnia.backend.catalog.SizeStock.syncProductStock(product);
        }

        Product updatedProduct =
                productRepository.save(product);

        if (notificationWriter != null && !Objects.equals(notificationPreviousStock, updatedProduct.getStock()))
            notificationWriter.low(updatedProduct, java.util.UUID.randomUUID().toString());
        BigDecimal newBuyerPrice = buyerPrice(updatedProduct);
        // No price before or after ("Na shkruani për çmimin"): the stored 0.00 is not a price to compare.
        if (notificationWriter != null && updatedProduct.getStatus() == ProductStatus.ACTIVE
                && !wasOnRequest && !updatedProduct.isPriceOnRequest()
                && previousBuyerPrice != null && newBuyerPrice != null
                && newBuyerPrice.compareTo(previousBuyerPrice) < 0) {
            notificationWriter.priceDrop(updatedProduct, previousBuyerPrice, newBuyerPrice);
        }
        return productMapper.toResponse(
                updatedProduct
        );
    }

    /** The price a buyer pays: the discount price when it is set and lower than the price. */
    static BigDecimal buyerPrice(Product product) {
        return com.omnia.backend.catalog.Pricing.buyerPrice(product);
    }

    /** "Na shkruani për çmimin": the request lists the product without a price. */
    private static boolean onRequest(ProductRequest request) {
        return Boolean.TRUE.equals(request.getPriceOnRequest());
    }

    /** The price to store: 0.00 for a product without a price, whatever was sent. */
    private static BigDecimal priceOf(ProductRequest request) {
        if (onRequest(request)) {
            return com.omnia.backend.catalog.PriceOnRequest.STORED_PRICE;
        }
        return request.getPrice();
    }

    /** The discount to store: none for a product without a price, whatever was sent. */
    private static BigDecimal discountOf(ProductRequest request) {
        if (onRequest(request)) {
            return null;
        }
        return com.omnia.backend.catalog.Pricing.normalizeDiscount(
                request.getPrice(), request.getDiscountPrice());
    }

    /** What is stored about the price: euro always, and the Lek amounts for a Lek-priced product. */
    private record PriceTerms(String currency, BigDecimal price, BigDecimal discountPrice,
                              BigDecimal priceLek, BigDecimal discountPriceLek) {
    }

    /**
     * The price to store for a request; {@code existing} is the product being updated (null on create).
     * "ALL": the Lek amounts as sent and their euro value at today's rate (price / discountPrice of
     * the request are ignored). "EUR", and a product without a price: euro as always, no Lek amounts.
     * No priceCurrency (clients that do not know it): a Lek-priced product whose euro price and
     * discount come back unchanged stays exactly as it is; anything else is a euro price.
     */
    private PriceTerms priceTerms(ProductRequest request, Product existing) {
        String currency = request.getPriceCurrency();
        if (!onRequest(request) && com.omnia.backend.catalog.LekPricing.ALL.equals(currency)) {
            BigDecimal rate = ExchangeRates.pricingRate(exchangeRates);
            BigDecimal priceLek = request.getPriceLek().setScale(2, java.math.RoundingMode.HALF_UP);
            BigDecimal discountLek = request.getDiscountPriceLek() == null ? null
                    : request.getDiscountPriceLek().setScale(2, java.math.RoundingMode.HALF_UP);
            BigDecimal price = com.omnia.backend.catalog.LekPricing.euroPrice(priceLek, rate);
            return new PriceTerms(com.omnia.backend.catalog.LekPricing.ALL, price,
                    com.omnia.backend.catalog.LekPricing.euroDiscount(discountLek, rate, price), priceLek, discountLek);
        }
        if (!onRequest(request) && currency == null && existing != null && !existing.isPriceOnRequest()
                && com.omnia.backend.catalog.LekPricing.is(existing)
                && request.getPrice() != null && request.getPrice().compareTo(existing.getPrice()) == 0
                && sameAmount(discountOf(request), com.omnia.backend.catalog.Pricing.validDiscount(
                        existing.getPrice(), existing.getDiscountPrice()))) {
            return new PriceTerms(existing.getPriceCurrency(), existing.getPrice(), existing.getDiscountPrice(),
                    existing.getPriceLek(), existing.getDiscountPriceLek());
        }
        return new PriceTerms(com.omnia.backend.catalog.LekPricing.EUR, priceOf(request), discountOf(request), null, null);
    }

    private static boolean sameAmount(BigDecimal a, BigDecimal b) {
        return a == null ? b == null : b != null && a.compareTo(b) == 0;
    }

    private static List<com.omnia.backend.catalog.ProductSizes.SizeInput> sizeInputs(
            ProductRequest request) {
        if (request.getSizes() == null) return null;
        return request.getSizes().stream()
                .map(size -> size == null ? null
                        : new com.omnia.backend.catalog.ProductSizes.SizeInput(
                                size.getValue(), size.getStock(), size.getColor()))
                .toList();
    }

    private static void requireStock(ProductRequest request) {
        if (request.getStock() == null) {
            throw new IllegalArgumentException("Stock is required for a product without sizes");
        }
    }

    private static final String COLOR_FIELD = "color";

    private static final String SIZES_NEEDED_WITH_COLORS =
            "Dërgo edhe masat kur dërgon ngjyrat: çdo masë me ngjyrën e saj";

    private static List<com.omnia.backend.catalog.ProductSizes.ColorInput> colorInputs(
            ProductRequest request) {
        if (request.getColors() == null) return null;
        return request.getColors().stream()
                .map(color -> color == null ? null
                        : new com.omnia.backend.catalog.ProductSizes.ColorInput(
                                color.getName(), color.getHex(), color.getImageId()))
                .toList();
    }

    /** The text the server keeps in the listing field "color" for the product's colours. */
    private static String colorAttributeOf(Product product) {
        return com.omnia.backend.catalog.ProductSizes.colorAttribute(
                com.omnia.backend.catalog.ProductSizes.colorsOf(product).stream()
                        .map(com.omnia.backend.entity.ProductColor::getName).toList());
    }

    private static java.util.Map<String, Object> withoutColor(java.util.Map<String, Object> attributes) {
        if (attributes == null || !attributes.containsKey(COLOR_FIELD)) return attributes;
        java.util.Map<String, Object> out = new java.util.LinkedHashMap<>(attributes);
        out.remove(COLOR_FIELD);
        return out;
    }

    /**
     * The attributes with "color" set to the colour names joined with ", ",
     * so the catalogue filter on that field finds the product by its colours.
     */
    private static java.util.Map<String, Object> withColorAttribute(
            java.util.Map<String, Object> attributes, List<String> names) {
        java.util.Map<String, Object> out = attributes == null
                ? new java.util.LinkedHashMap<>() : new java.util.LinkedHashMap<>(attributes);
        out.put(COLOR_FIELD, com.omnia.backend.catalog.ProductSizes.colorAttribute(names));
        return out;
    }

    /**
     * What an update writes: {@code sizes} null leaves the sizes as they are,
     * {@code colors} null leaves the colours as they are (an empty list removes them).
     */
    private record SizePlan(List<com.omnia.backend.catalog.ProductSizes.SizeInput> sizes,
                            List<com.omnia.backend.catalog.ProductSizes.ColorInput> colors) {
    }

    /**
     * The sizes and colours an update writes.
     * Sent sizes replace the current ones. Moving to a category without sizes
     * drops them, with the colours. Moving between clothing and shoes needs
     * the new sizes, since "M" is not a shoe number.
     *
     * <p>Sent colours replace the current ones and need the sizes in the same
     * request. Sizes sent without "colors" keep the product's colours, so each
     * must name one: a client that does not know colours cannot change the
     * sizes of a product with colours (it would silently drop them).
     */
    private SizePlan sizesForUpdate(
            Product product,
            com.omnia.backend.enums.CategoryKind previousKind,
            com.omnia.backend.enums.CategoryKind targetKind,
            ProductRequest request) {
        boolean hasSizes = product.getVariants().stream()
                .anyMatch(com.omnia.backend.catalog.ProductSizes::isSize);
        boolean hasColors = com.omnia.backend.catalog.ProductSizes.hasColors(product);
        boolean sizedKind = com.omnia.backend.catalog.ProductSizes.supportsSizes(targetKind);

        List<com.omnia.backend.catalog.ProductSizes.ColorInput> requested = colorInputs(request);
        if (requested != null && requested.isEmpty() && !hasColors) {
            requested = null; // "no colours" for a product without colours: nothing to do
        }
        if (requested != null) {
            if (request.getSizes() == null) {
                throw new IllegalArgumentException(SIZES_NEEDED_WITH_COLORS);
            }
            List<com.omnia.backend.catalog.ProductSizes.ColorInput> colors =
                    com.omnia.backend.catalog.ProductSizes.normalizeColors(targetKind, requested);
            List<com.omnia.backend.catalog.ProductSizes.SizeInput> sizes =
                    com.omnia.backend.catalog.ProductSizes.normalize(targetKind, sizeInputs(request), colors);
            return new SizePlan(sizes.isEmpty() && !hasSizes ? null : sizes, colors);
        }

        if (request.getSizes() != null) {
            if (hasColors && sizedKind) {
                boolean withoutColor = request.getSizes().isEmpty() || request.getSizes().stream()
                        .anyMatch(size -> size == null || size.getColor() == null || size.getColor().isBlank());
                if (withoutColor) {
                    throw new IllegalArgumentException(
                            "Ky produkt ka ngjyra: çdo masë duhet të ketë ngjyrën e saj. "
                                    + "Ndryshoji masat nga forma e produktit në faqen e internetit.");
                }
                List<com.omnia.backend.catalog.ProductSizes.ColorInput> current =
                        com.omnia.backend.catalog.ProductSizes.colorsOf(product).stream()
                                .map(color -> new com.omnia.backend.catalog.ProductSizes.ColorInput(
                                        color.getName(), color.getHex(), null))
                                .toList();
                return new SizePlan(com.omnia.backend.catalog.ProductSizes.normalize(
                        targetKind, sizeInputs(request), current), null);
            }
            List<com.omnia.backend.catalog.ProductSizes.SizeInput> sizes =
                    com.omnia.backend.catalog.ProductSizes.normalize(targetKind, sizeInputs(request));
            // Reached with colours only when the new category has no sizes: they go with the sizes.
            return new SizePlan(sizes.isEmpty() && !hasSizes ? null : sizes, hasColors ? List.of() : null);
        }
        if (!hasSizes) return new SizePlan(null, hasColors && !sizedKind ? List.of() : null);
        if (!sizedKind) return new SizePlan(List.of(), hasColors ? List.of() : null);
        if (previousKind != targetKind) {
            throw new IllegalArgumentException("Dërgo masat për kategorinë e re");
        }
        return new SizePlan(null, null);
    }

    private ProductColorWriter colorWriter() {
        if (colorWriter == null) throw new IllegalStateException("Product colours are not available");
        return colorWriter;
    }

    private ProductSizeWriter sizeWriter() {
        if (sizeWriter == null) throw new IllegalStateException("Product sizes are not available");
        return sizeWriter;
    }

    @Override
    @Transactional
    public void deleteProduct(Long id) {

        Product product = findProduct(id);

        User currentUser =
                currentUserService
                        .findCurrentUser()
                        .orElse(null);

        if (!isPlatformAdministrator(currentUser)) {
            Organization organization =
                    product.getOrganization();

            requireOrganizationOwnedProduct(
                    organization
            );

            accessService.requireCanDeleteProduct(
                    organization.getId(),
                    product.getCategory().getId()
            );
        }

        product.setStatus(ProductStatus.INACTIVE);

        productRepository.save(product);
    }

    /**
     * Undo of {@link #deleteProduct}: the soft delete only sets the status, so only the status
     * comes back. Platform admins only; the shop's own members cannot do it.
     * Refused when the listing could not honestly be online: its company is not ACTIVE or its
     * category no longer accepts listings (the same two things a new product needs).
     */
    @Override
    @Transactional
    public ProductResponse reactivateProduct(Long id) {

        currentUserService.requirePlatformAdmin();

        Product product = findProduct(id);

        if (product.getStatus() != ProductStatus.INACTIVE) {
            AdminAudit.note("Produkti: " + product.getName() + " (pa ndryshim)");
            return productMapper.toResponse(product);
        }

        // Legacy products without a company are managed by platform admins and have none to check.
        Organization organization = product.getOrganization();
        if (organization != null && !organization.isActive()) {
            throw new com.omnia.backend.common.exception.ConflictException(
                    "Produkti nuk mund të riaktivizohet: kompania e tij nuk është aktive");
        }
        Category category = product.getCategory();
        if (category != null
                && category.getStatus() == com.omnia.backend.enums.CategoryStatus.INACTIVE) {
            throw new com.omnia.backend.common.exception.ConflictException(
                    "Produkti nuk mund të riaktivizohet: kategoria e tij nuk është aktive");
        }

        product.setStatus(ProductStatus.ACTIVE);
        Product reactivated = productRepository.save(product);

        AdminAudit.note("Produkti: " + reactivated.getName());
        return productMapper.toResponse(reactivated);
    }

    /**
     * A product the caller may see: hidden ones only for their company and platform admins;
     * one without a price also for clients that named the feature {@code price-on-request}.
     */
    private Product findVisibleProduct(Long productId) {
        Product product = findProduct(productId);
        if (product.getStatus() == ProductStatus.INACTIVE) {
            Long organizationId = product.getOrganization() == null
                    ? null : product.getOrganization().getId();
            if (!accessService.canSeeHiddenProducts(organizationId)) {
                throw new ResourceNotFoundException("Product not found");
            }
        } else if (com.omnia.backend.catalog.PriceOnRequest.hiddenFromClient(product)) {
            Long organizationId = product.getOrganization() == null
                    ? null : product.getOrganization().getId();
            if (!accessService.canSeeHiddenProducts(organizationId)) {
                throw new ResourceNotFoundException("Product not found");
            }
        }
        return product;
    }

    /**
     * Sorting by price or discount price: products without a price come last in both directions
     * (their stored 0.00 is not a price). Other sorts are left as they are.
     */
    private static Sort priceLast(Sort sort) {
        boolean byPrice = sort.stream().anyMatch(order ->
                order.getProperty().equals("price") || order.getProperty().equals("discountPrice"));
        return byPrice ? Sort.by(Sort.Direction.ASC, "priceOnRequest").and(sort) : sort;
    }

    private Product findProduct(Long productId) {

        if (productId == null || productId <= 0) {
            throw new IllegalArgumentException(
                    "Product id must be positive"
            );
        }

        return productRepository
                .findById(productId)
                .orElseThrow(() ->
                        new ResourceNotFoundException(
                                "Product not found"
                        )
                );
    }

    private Category findCategory(Long categoryId) {

        if (categoryId == null || categoryId <= 0) {
            throw new IllegalArgumentException(
                    "Category id must be positive"
            );
        }

        return categoryRepository
                .findById(categoryId)
                .orElseThrow(() ->
                        new ResourceNotFoundException(
                                "Category not found"
                        )
                );
    }

    private void requireActiveCategory(Category category) {
        if (category.getStatus() == com.omnia.backend.enums.CategoryStatus.INACTIVE) {
            throw new IllegalArgumentException(
                    "New listings are not accepted in this category"
            );
        }
    }

    private boolean carOnline() {
        return com.omnia.backend.catalog.CatalogSettings.carOnline(catalogSettings);
    }

    private Organization findRequestedOrganization(
            Long organizationId
    ) {
        if (organizationId == null) {
            return null;
        }

        if (organizationId <= 0) {
            throw new IllegalArgumentException(
                    "Organization id must be positive"
            );
        }

        Organization organization =
                organizationRepository
                        .findById(organizationId)
                        .orElseThrow(() ->
                                new ResourceNotFoundException(
                                        "Organization not found"
                                )
                        );

        if (!organization.isActive()) {
            throw new IllegalArgumentException(
                    "Organization is not active"
            );
        }

        return organization;
    }

    /**
     * A PRIVATE seller ("Shitës privat") may have at most 30 ACTIVE products. Platform admins
     * bypass it (callers only invoke this for non-admins). The company row is locked so two
     * concurrent creates cannot both take the last place.
     */
    private void requirePrivateSellerRoom(Organization organization) {
        if (organization.getSellerType() != com.omnia.backend.enums.SellerType.PRIVATE) {
            return;
        }
        organizationRepository.findForEditor(organization.getId());
        long active = productRepository.countByOrganizationIdAndStatus(
                organization.getId(), ProductStatus.ACTIVE);
        if (active >= SellerApplicationRules.PRIVATE_ACTIVE_PRODUCT_LIMIT) {
            throw new IllegalArgumentException(SellerApplicationRules.PRIVATE_LIMIT_MESSAGE);
        }
    }

    private boolean isPlatformAdministrator(
            User currentUser
    ) {
        return currentUserService
                .hasCurrentPlatformAdminAuthority()
                || currentUserService
                .hasPlatformAdminAccess(currentUser);
    }

    private void requireOrganizationOwnedProduct(
            Organization organization
    ) {
        if (organization == null) {
            /*
             * Legacy products without an organization can
             * only be managed by the platform administrator.
             * This method throws automatically when the
             * current user is not a platform administrator.
             */
            currentUserService.requirePlatformAdmin();
        }
    }

    private boolean sameOrganization(
            Organization first,
            Organization second
    ) {
        return first != null
                && second != null
                && Objects.equals(
                first.getId(),
                second.getId()
        );
    }

    private void validatePagination(
            int page,
            int size
    ) {
        if (page < 0) {
            throw new IllegalArgumentException(
                    "Page number must not be negative"
            );
        }

        if (size < 1 || size > MAX_PAGE_SIZE) {
            throw new IllegalArgumentException(
                    "Page size must be between 1 and "
                            + MAX_PAGE_SIZE
            );
        }
    }

    private void validatePriceRange(
            BigDecimal minPrice,
            BigDecimal maxPrice
    ) {
        if (minPrice != null
                && minPrice.compareTo(
                BigDecimal.ZERO
        ) < 0) {
            throw new IllegalArgumentException(
                    "Minimum price must not be negative"
            );
        }

        if (maxPrice != null
                && maxPrice.compareTo(
                BigDecimal.ZERO
        ) < 0) {
            throw new IllegalArgumentException(
                    "Maximum price must not be negative"
            );
        }

        if (minPrice != null
                && maxPrice != null
                && minPrice.compareTo(maxPrice) > 0) {
            throw new IllegalArgumentException(
                    "Minimum price must not be greater "
                            + "than maximum price"
            );
        }
    }

    private String resolveSortField(
            String sortBy
    ) {
        if (sortBy == null || sortBy.isBlank()) {
            throw new IllegalArgumentException(
                    "Sort field must not be blank"
            );
        }

        String requestedField = sortBy.trim();

        return ALLOWED_SORT_FIELDS
                .stream()
                .filter(field ->
                        field.equalsIgnoreCase(
                                requestedField
                        )
                )
                .findFirst()
                .orElseThrow(() ->
                        new IllegalArgumentException(
                                "Unsupported sort field. Allowed values: "
                                        + String.join(
                                        ", ",
                                        ALLOWED_SORT_FIELDS
                                )
                                        + ", "
                                        + java.util.Arrays.stream(
                                                com.omnia.backend.catalog.CatalogSort.values())
                                        .map(com.omnia.backend.catalog.CatalogSort::key)
                                        .collect(java.util.stream.Collectors.joining(", "))
                        )
                );
    }

    private Sort.Direction resolveSortDirection(
            String sortDir
    ) {
        if (sortDir == null || sortDir.isBlank()) {
            throw new IllegalArgumentException(
                    "Sort direction must not be blank"
            );
        }

        return switch (
                sortDir.trim()
                        .toLowerCase(Locale.ROOT)
                ) {
            case "asc" -> Sort.Direction.ASC;
            case "desc" -> Sort.Direction.DESC;
            default -> throw new IllegalArgumentException(
                    "Sort direction must be either asc or desc"
            );
        };
    }
}
