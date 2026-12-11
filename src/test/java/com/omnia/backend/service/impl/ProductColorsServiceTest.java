package com.omnia.backend.service.impl;

import com.omnia.backend.dto.request.ProductRequest;
import com.omnia.backend.dto.request.ProductRequest.ColorRequest;
import com.omnia.backend.dto.request.ProductRequest.SizeRequest;
import com.omnia.backend.dto.request.ProductVariantRequest;
import com.omnia.backend.dto.response.ProductResponse;
import com.omnia.backend.entity.Category;
import com.omnia.backend.entity.Product;
import com.omnia.backend.entity.ProductColor;
import com.omnia.backend.entity.ProductImage;
import com.omnia.backend.entity.ProductVariant;
import com.omnia.backend.enums.CategoryKind;
import com.omnia.backend.enums.ProductStatus;
import com.omnia.backend.mapper.ProductMapper;
import com.omnia.backend.repository.CartItemRepository;
import com.omnia.backend.repository.CategoryRepository;
import com.omnia.backend.repository.OrganizationRepository;
import com.omnia.backend.repository.ProductColorRepository;
import com.omnia.backend.repository.ProductRepository;
import com.omnia.backend.repository.ProductVariantRepository;
import com.omnia.backend.security.service.CurrentUserService;
import com.omnia.backend.security.service.OrganizationAccessService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** Product create / update with colours (ProductRequest.colors) and the product payload. */
@ExtendWith(MockitoExtension.class)
class ProductColorsServiceTest {

    @Mock private ProductRepository productRepository;
    @Mock private CategoryRepository categoryRepository;
    @Mock private OrganizationRepository organizationRepository;
    @Mock private OrganizationAccessService accessService;
    @Mock private CurrentUserService currentUserService;
    @Mock private ProductVariantRepository variantRepository;
    @Mock private ProductColorRepository colorRepository;
    @Mock private CartItemRepository cartItemRepository;

    private ProductServiceImpl service;
    private Category clothing;
    private Category shoes;
    private Category general;
    private final AtomicLong ids = new AtomicLong(500);

    @BeforeEach
    void setUp() {
        service = new ProductServiceImpl(productRepository, categoryRepository, organizationRepository,
                new ProductMapper(), accessService, currentUserService);
        service.setSizeWriter(new ProductSizeWriter(variantRepository, cartItemRepository));
        service.setColorWriter(new ProductColorWriter(colorRepository));
        lenient().when(currentUserService.hasCurrentPlatformAdminAuthority()).thenReturn(true);

        clothing = Category.builder().id(1L).name("Veshje").kind(CategoryKind.CLOTHING).build();
        shoes = Category.builder().id(2L).name("Atlete & Këpucë").kind(CategoryKind.SHOES).build();
        general = Category.builder().id(3L).name("Elektronike").kind(CategoryKind.GENERAL).build();
        for (Category c : List.of(clothing, shoes, general)) {
            lenient().when(categoryRepository.findById(c.getId())).thenReturn(Optional.of(c));
        }
        lenient().when(productRepository.save(any(Product.class))).thenAnswer(invocation -> {
            Product p = invocation.getArgument(0);
            if (p.getId() == null) p.setId(10L);
            return p;
        });
        lenient().when(variantRepository.save(any(ProductVariant.class))).thenAnswer(invocation -> {
            ProductVariant v = invocation.getArgument(0);
            if (v.getId() == null) v.setId(ids.incrementAndGet());
            return v;
        });
        lenient().when(colorRepository.save(any(ProductColor.class))).thenAnswer(invocation -> {
            ProductColor c = invocation.getArgument(0);
            if (c.getId() == null) c.setId(ids.incrementAndGet());
            return c;
        });
    }

    private static ProductRequest request(long categoryId, Integer stock, List<ColorRequest> colors,
                                          List<SizeRequest> sizes) {
        return ProductRequest.builder().name("Fustan").price(new BigDecimal("20.00"))
                .categoryId(categoryId).stock(stock).colors(colors).sizes(sizes).build();
    }

    private static ColorRequest color(String name, String hex) {
        return ColorRequest.builder().name(name).hex(hex).build();
    }

    private static SizeRequest size(String color, String value, int stock) {
        return SizeRequest.builder().color(color).value(value).stock(stock).build();
    }

    /**
     * A dress in "Rozë" (M: 3, L: 2; ids 100, 101) and "E zezë" (M: 1; id 102),
     * with one photo (id 77).
     */
    private Product dress() {
        Product p = Product.builder().id(10L).name("Fustan").price(new BigDecimal("20.00"))
                .category(clothing).status(ProductStatus.ACTIVE).stock(6)
                .attributes(new java.util.LinkedHashMap<>(Map.of("color", "Rozë, E zezë"))).build();
        p.getImages().add(ProductImage.builder().id(77L).product(p).legacyImageUrl("https://img.example/77.jpg")
                .isPrimary(true).build());
        p.getColors().add(ProductColor.builder().id(1L).product(p).name("Rozë").hex("#fdbec2").position(0).build());
        p.getColors().add(ProductColor.builder().id(2L).product(p).name("E zezë").hex("#000000").position(1).build());
        p.getVariants().add(row(p, 100L, "Rozë", "M", 3));
        p.getVariants().add(row(p, 101L, "Rozë", "L", 2));
        p.getVariants().add(row(p, 102L, "E zezë", "M", 1));
        lenient().when(productRepository.findById(10L)).thenReturn(Optional.of(p));
        lenient().when(productRepository.findByIdForUpdate(10L)).thenReturn(Optional.of(p));
        return p;
    }

    private static ProductVariant row(Product p, long id, String color, String value, int stock) {
        return ProductVariant.builder().id(id).product(p).variantName("SIZE").color(color)
                .variantValue(value).priceAdjustment(BigDecimal.ZERO).stock(stock).build();
    }

    private static List<String> labels(ProductResponse response) {
        return response.getSizes().stream().map(ProductResponse.SizeView::getLabel).toList();
    }

    private static List<String> colorNames(ProductResponse response) {
        return response.getColors().stream().map(ProductResponse.ColorView::getName).toList();
    }

    private static void refused(Runnable action, String expectedText) {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, action::run);
        assertTrue(e.getMessage().contains(expectedText), e.getMessage());
    }

    @Test
    void createWithColoursStoresOneRowPerColourAndSize() {
        ProductResponse response = service.createProduct(request(1L, 99,
                List.of(color(" Rozë", "#FDBEC2"), color("E zezë", "#000000")),
                List.of(size("e zezë", "M", 1), size("Rozë", "3XL", 2), size("ROZË", "m", 3))));

        assertEquals(6, response.getStock(), "stock is the sum of all rows");
        assertTrue(response.isSizeRequired());
        assertEquals(List.of("Rozë", "E zezë"), colorNames(response));
        assertEquals("#fdbec2", response.getColors().get(0).getHex());
        assertNull(response.getColors().get(0).getImageUrl());

        assertEquals(List.of("Rozë · M", "Rozë · 3XL", "E zezë · M"), labels(response));
        ProductResponse.SizeView first = response.getSizes().get(1);
        assertEquals("XXXL", first.getValue());
        assertEquals("3XL", first.getSizeLabel());
        assertEquals("Rozë", first.getColor());
        assertEquals(2, first.getStock());
        assertNotNull(first.getId());
        assertEquals("E zezë", response.getSizes().get(2).getColor(), "stored with the colour's spelling");

        assertEquals("Rozë, E zezë", response.getAttributes().get("color"),
                "the catalogue filter on the colour field finds the product");
        verify(colorRepository, times(2)).save(any(ProductColor.class));
        verify(variantRepository, times(3)).save(any(ProductVariant.class));
    }

    @Test
    void createRefusesColoursThatBreakTheRules() {
        List<ColorRequest> pink = List.of(color("Rozë", "#fdbec2"));
        // Colours need the sizes in the same request.
        refused(() -> service.createProduct(request(1L, 5, pink, null)), "Dërgo edhe masat");
        // Only clothing and shoes.
        refused(() -> service.createProduct(request(3L, 5, pink, List.of())), "vetëm për veshje dhe këpucë");
        // Every size names a colour of the product; every colour has a size.
        refused(() -> service.createProduct(request(1L, null, pink, List.of(size(null, "M", 1)))), "Zgjidh ngjyrën");
        refused(() -> service.createProduct(request(1L, null, pink, List.of(size("Blu", "M", 1)))), "Blu");
        refused(() -> service.createProduct(request(1L, null,
                List.of(color("Rozë", "#fdbec2"), color("Blu", "#0000ff")), List.of(size("Rozë", "M", 1)))), "Blu");
        refused(() -> service.createProduct(request(1L, null, pink,
                List.of(size("Rozë", "M", 1), size("rozë", "m", 2)))), "përsëritet");
        refused(() -> service.createProduct(request(1L, null,
                List.of(color("Rozë", "#fdbec2"), color("rozë", "#000000")), List.of(size("Rozë", "M", 1)))),
                "përsëritet");
        refused(() -> service.createProduct(request(1L, null, List.of(color("Rozë", "pink")),
                List.of(size("Rozë", "M", 1)))), "#rrggbb");
        // A photo can only be chosen once the product has photos.
        refused(() -> service.createProduct(request(1L, null,
                List.of(ColorRequest.builder().name("Rozë").hex("#fdbec2").imageId(77L).build()),
                List.of(size("Rozë", "M", 1)))), "Fotoja");
        // Without colours a size cannot name one.
        refused(() -> service.createProduct(request(1L, null, null, List.of(size("Rozë", "M", 1)))),
                "nuk ka ngjyra");
        verify(productRepository, never()).save(any());
        verifyNoInteractions(colorRepository, variantRepository);
    }

    @Test
    void aProductWithoutColoursIsUnchanged() {
        ProductResponse response = service.createProduct(request(1L, null, List.of(),
                List.of(size(null, "L", 1), size(" ", "M", 3))));

        assertTrue(response.getColors().isEmpty());
        assertEquals(List.of("M", "L"), labels(response));
        for (ProductResponse.SizeView view : response.getSizes()) {
            assertNull(view.getColor());
            assertEquals(view.getLabel(), view.getSizeLabel());
        }
        assertNull(response.getAttributes());
        verifyNoInteractions(colorRepository);

        // An unsized product: no colours, no sizes, the stock of the request.
        ProductResponse plain = service.createProduct(request(3L, 7, null, null));
        assertTrue(plain.getColors().isEmpty());
        assertTrue(plain.getSizes().isEmpty());
        assertEquals(7, plain.getStock());
    }

    @Test
    void updateReplacesColoursAndSizesKeepingIdsOfThePairsThatStay() {
        Product p = dress();
        when(cartItemRepository.existsByVariantId(101L)).thenReturn(true);
        when(cartItemRepository.existsByVariantId(102L)).thenReturn(false);

        // "E zezë" goes, "Blu" comes first, "Rozë" keeps M (new stock) and loses L (held by a cart line).
        ProductResponse response = service.updateProduct(10L, request(1L, null,
                List.of(color("Blu", "#0000FF"), color("rozë", "#ff00ff")),
                List.of(size("Rozë", "M", 5), size("Blu", "S", 2))));

        assertEquals(List.of("Blu", "rozë"), colorNames(response));
        assertEquals("#ff00ff", response.getColors().get(1).getHex());
        assertEquals(List.of("Blu · S", "rozë · M", "rozë · L"), labels(response));
        assertEquals(100L, response.getSizes().get(1).getId(), "a pair that stays keeps its id");
        assertEquals(5, response.getSizes().get(1).getStock());
        assertEquals(101L, response.getSizes().get(2).getId());
        assertEquals(0, response.getSizes().get(2).getStock(), "a removed size in an open cart stays sold out");
        assertEquals(7, response.getStock());
        assertEquals("Blu, rozë", response.getAttributes().get("color"));

        // The colour row of "Rozë" is kept (renamed), the one of "E zezë" is deleted with its size.
        assertEquals(1L, p.getColors().stream().filter(c -> c.getName().equals("rozë")).findFirst()
                .orElseThrow().getId());
        verify(colorRepository).delete(argThat(c -> "E zezë".equals(c.getName())));
        verify(colorRepository, times(1)).save(any(ProductColor.class));
        verify(variantRepository).delete(argThat(v -> v.getId() == 102L));
        verify(variantRepository, times(1)).delete(any());
        verify(productRepository).findByIdForUpdate(10L);
    }

    @Test
    void aRowOfARemovedColourHeldByACartStaysSoldOutButIsNotListed() {
        Product p = dress();
        when(cartItemRepository.existsByVariantId(102L)).thenReturn(true);

        ProductResponse response = service.updateProduct(10L, request(1L, null,
                List.of(color("Rozë", "#fdbec2")),
                List.of(size("Rozë", "M", 3), size("Rozë", "L", 2))));

        assertEquals(List.of("Rozë"), colorNames(response));
        assertEquals(List.of("Rozë · M", "Rozë · L"), labels(response));
        ProductVariant black = p.getVariants().stream().filter(v -> v.getId() == 102L).findFirst().orElseThrow();
        assertEquals(0, black.getStock());
        assertEquals(5, response.getStock());
        verify(variantRepository, never()).delete(any());
    }

    @Test
    void anOldClientCannotChangeTheSizesOfAProductWithColours() {
        Product p = dress();

        // The released app sends sizes without colours and no "colors" field.
        refused(() -> service.updateProduct(10L, request(1L, null, null,
                List.of(size(null, "M", 9), size(null, "L", 9)))), "Ky produkt ka ngjyra");
        refused(() -> service.updateProduct(10L, request(1L, 4, null, new ArrayList<>())), "Ky produkt ka ngjyra");
        refused(() -> service.updateProduct(10L, request(1L, null, null,
                List.of(size("Rozë", "M", 9), size(null, "L", 9)))), "Ky produkt ka ngjyra");

        assertEquals(2, p.getColors().size());
        assertEquals(List.of(3, 2, 1), p.getVariants().stream().map(ProductVariant::getStock).toList());
        verifyNoInteractions(colorRepository, variantRepository);
        verify(productRepository, never()).save(any());
    }

    @Test
    void anOldClientCanStillEditTheOtherFieldsOfAProductWithColours() {
        dress();

        // No sizes, no colours, and the colour text it read from the product sent back as an attribute.
        ProductRequest edit = request(1L, 50, null, null);
        edit.setName("Fustan veror");
        edit.setAttributes(Map.of("color", "Rozë, E zezë"));
        ProductResponse response = service.updateProduct(10L, edit);

        assertEquals("Fustan veror", response.getName());
        assertEquals(6, response.getStock());
        assertEquals(List.of("Rozë", "E zezë"), colorNames(response));
        assertEquals(3, response.getSizes().size());
        assertEquals("Rozë, E zezë", response.getAttributes().get("color"));
        verifyNoInteractions(colorRepository, variantRepository);
    }

    @Test
    void sizesWithTheirColoursCanBeSentWithoutTheColoursField() {
        dress();

        ProductResponse response = service.updateProduct(10L, request(1L, null, null,
                List.of(size("rozë", "M", 7), size("E ZEZË", "M", 0), size("E zezë", "XL", 4))));

        assertEquals(List.of("Rozë", "E zezë"), colorNames(response));
        assertEquals(List.of("Rozë · M", "E zezë · M", "E zezë · XL"), labels(response));
        assertEquals(11, response.getStock());
        verifyNoInteractions(colorRepository);

        // A colour left without a size, or an unknown one, is refused.
        refused(() -> service.updateProduct(10L, request(1L, null, null, List.of(size("Rozë", "M", 1)))),
                "E zezë");
        refused(() -> service.updateProduct(10L, request(1L, null, null,
                List.of(size("Rozë", "M", 1), size("Blu", "M", 1)))), "Blu");
    }

    @Test
    void coloursSentWithoutSizesAreRefused() {
        dress();
        refused(() -> service.updateProduct(10L, request(1L, null,
                List.of(color("Rozë", "#fdbec2")), null)), "Dërgo edhe masat");
        refused(() -> service.updateProduct(10L, request(1L, 3, List.of(), null)), "Dërgo edhe masat");
        verifyNoInteractions(colorRepository, variantRepository);
    }

    @Test
    void anEmptyColourListRemovesTheColoursAndTakesPlainSizes() {
        Product p = dress();

        ProductResponse response = service.updateProduct(10L, request(1L, null, List.of(),
                List.of(size(null, "M", 4))));

        assertTrue(response.getColors().isEmpty());
        assertTrue(p.getColors().isEmpty());
        assertEquals(List.of("M"), labels(response));
        assertNull(response.getSizes().get(0).getColor());
        assertEquals(4, response.getStock());
        assertNull(response.getAttributes(), "the colour text written by the server goes with the colours");
        verify(colorRepository, times(2)).delete(any());
        verify(variantRepository, times(3)).delete(any());
    }

    @Test
    void aProductThatBecomesUnsizedLosesItsColours() {
        Product p = dress();

        ProductResponse response = service.updateProduct(10L, request(1L, 9, List.of(), List.of()));

        assertTrue(response.getColors().isEmpty());
        assertTrue(response.getSizes().isEmpty());
        assertFalse(response.isSizeRequired());
        assertEquals(9, response.getStock());
        assertTrue(p.getColors().isEmpty());
        assertTrue(p.getVariants().isEmpty());
        verify(cartItemRepository, times(3)).deleteByVariantId(any());
    }

    @Test
    void movingToAKindWithoutSizesDropsColoursWithTheSizes() {
        Product p = dress();

        ProductResponse response = service.updateProduct(10L, request(3L, 8, null, null));

        assertEquals(8, response.getStock());
        assertTrue(response.getColors().isEmpty());
        assertTrue(response.getSizes().isEmpty());
        assertTrue(p.getColors().isEmpty());
        assertTrue(p.getVariants().isEmpty());
        verify(colorRepository, times(2)).delete(any());

        // Colours cannot be sent for such a kind.
        dress();
        refused(() -> service.updateProduct(10L, request(3L, 8,
                List.of(color("Rozë", "#fdbec2")), List.of())), "vetëm për veshje dhe këpucë");
    }

    @Test
    void movingBetweenClothingAndShoesKeepsColoursWhenTheNewSizesNameThem() {
        dress();
        refused(() -> service.updateProduct(10L, request(2L, null, null, null)), "kategorinë e re");

        ProductResponse response = service.updateProduct(10L, request(2L, null, null,
                List.of(size("Rozë", "38", 1), size("E zezë", "42.5", 2))));
        assertEquals(List.of("Rozë · 38", "E zezë · 42.5"), labels(response));
        assertEquals(List.of("Rozë", "E zezë"), colorNames(response));
    }

    @Test
    void aColourCanShowOneOfTheProductsPhotos() {
        Product p = dress();
        List<SizeRequest> sizes = List.of(size("Rozë", "M", 3), size("E zezë", "M", 1));

        ProductResponse response = service.updateProduct(10L, request(1L, null, List.of(
                ColorRequest.builder().name("Rozë").hex("#fdbec2").imageId(77L).build(),
                color("E zezë", "#000000")), sizes));

        assertEquals("https://img.example/77.jpg", response.getColors().get(0).getImageUrl());
        assertEquals(response.getImageUrls().get(0), response.getColors().get(0).getImageUrl());
        assertNull(response.getColors().get(1).getImageUrl());
        assertEquals(77L, p.getColors().get(0).getImage().getId());

        // A photo of another product (or none at all) is refused, and nothing changes.
        refused(() -> service.updateProduct(10L, request(1L, null, List.of(
                color("Rozë", "#fdbec2"),
                ColorRequest.builder().name("E zezë").hex("#000000").imageId(78L).build()), sizes)), "Fotoja");
        assertEquals(77L, p.getColors().get(0).getImage().getId());
    }

    @Test
    void theSingleSizeEndpointsRefuseAProductWithColours() {
        Product p = dress();
        ProductVariantServiceImpl variants = new ProductVariantServiceImpl(productRepository, variantRepository,
                accessService, currentUserService, cartItemRepository);
        when(variantRepository.findById(100L)).thenReturn(Optional.of(p.getVariants().get(0)));
        ProductVariantRequest size = new ProductVariantRequest();
        size.setVariantName("SIZE");
        size.setVariantValue("XL");
        size.setStock(1);

        refused(() -> variants.addVariant(10L, size), "Ky produkt ka ngjyra");
        refused(() -> variants.updateVariant(100L, size), "Ky produkt ka ngjyra");
        refused(() -> variants.deleteVariant(100L), "Ky produkt ka ngjyra");
        assertEquals(3, p.getVariants().size());
        verify(variantRepository, never()).save(any());
        verify(variantRepository, never()).delete(any());
    }
}
