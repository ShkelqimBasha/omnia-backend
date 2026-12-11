package com.omnia.backend.catalog;

import com.omnia.backend.catalog.ProductSizes.ColorInput;
import com.omnia.backend.catalog.ProductSizes.SizeInput;
import com.omnia.backend.entity.Product;
import com.omnia.backend.entity.ProductColor;
import com.omnia.backend.entity.ProductVariant;
import com.omnia.backend.enums.CategoryKind;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static com.omnia.backend.catalog.ProductSizesTest.product;
import static com.omnia.backend.catalog.ProductSizesTest.size;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Colours of clothing and shoes: validation, labels, order and stock per (colour, size). */
class ProductColorsTest {

    private static final List<ColorInput> PINK_BLACK = List.of(
            new ColorInput("Rozë", "#fdbec2", null), new ColorInput("E zezë", "#000000", null));

    private static ColorInput color(String name, String hex) {
        return new ColorInput(name, hex, null);
    }

    private static void refused(Runnable action) {
        assertThrows(IllegalArgumentException.class, action::run);
    }

    @Test
    void colourNamesAreTrimmedAndHexIsStoredLowerCase() {
        List<ColorInput> colors = ProductSizes.normalizeColors(CategoryKind.CLOTHING, List.of(
                new ColorInput("  Rozë ", " #FDBEC2 ", 77L), color("E zezë", "#000000")));
        assertEquals(List.of(new ColorInput("Rozë", "#fdbec2", 77L), new ColorInput("E zezë", "#000000", null)),
                colors, "the order of the request is the display order");

        assertTrue(ProductSizes.normalizeColors(CategoryKind.SHOES, null).isEmpty());
        assertTrue(ProductSizes.normalizeColors(CategoryKind.GENERAL, List.of()).isEmpty());
    }

    @Test
    void colourRulesAreChecked() {
        refused(() -> ProductSizes.normalizeColors(CategoryKind.GENERAL, PINK_BLACK));
        refused(() -> ProductSizes.normalizeColors(CategoryKind.CLOTHING, List.of(color("  ", "#000000"))));
        refused(() -> ProductSizes.normalizeColors(CategoryKind.CLOTHING, List.of(color(null, "#000000"))));
        refused(() -> ProductSizes.normalizeColors(CategoryKind.CLOTHING,
                java.util.Collections.singletonList(null)));
        refused(() -> ProductSizes.normalizeColors(CategoryKind.CLOTHING,
                List.of(color("x".repeat(41), "#000000"))));
        assertEquals(1, ProductSizes.normalizeColors(CategoryKind.CLOTHING,
                List.of(color("x".repeat(40), "#000000"))).size());
        // Unique ignoring case, also for Albanian letters.
        refused(() -> ProductSizes.normalizeColors(CategoryKind.CLOTHING,
                List.of(color("Rozë", "#fdbec2"), color("ROZË", "#ffffff"))));
        for (String hex : new String[]{null, "", "fdbec2", "#fff", "#fdbec", "#fdbec2a", "#gggggg", "red"}) {
            refused(() -> ProductSizes.normalizeColors(CategoryKind.CLOTHING, List.of(color("Rozë", hex))));
        }
        refused(() -> ProductSizes.normalizeColors(CategoryKind.CLOTHING,
                List.of(new ColorInput("Rozë", "#fdbec2", 0L))));

        List<ColorInput> many = new ArrayList<>();
        for (int i = 0; i < ProductSizes.MAX_COLORS; i++) many.add(color("Ngjyra " + i, "#00000" + (i % 10)));
        assertEquals(ProductSizes.MAX_COLORS, ProductSizes.normalizeColors(CategoryKind.SHOES, many).size());
        many.add(color("Edhe një", "#ffffff"));
        refused(() -> ProductSizes.normalizeColors(CategoryKind.SHOES, many));
    }

    @Test
    void sizesOfAProductWithColoursNameTheirColourAndComeByColourThenSize() {
        List<SizeInput> sizes = ProductSizes.normalize(CategoryKind.CLOTHING, List.of(
                new SizeInput("L", 1, "e zezë"), new SizeInput("m", 2, "ROZË "),
                new SizeInput("S", 0, "E zezë"), new SizeInput("XL", 4, "Rozë")), PINK_BLACK);

        assertEquals(List.of(new SizeInput("M", 2, "Rozë"), new SizeInput("XL", 4, "Rozë"),
                new SizeInput("S", 0, "E zezë"), new SizeInput("L", 1, "E zezë")), sizes,
                "the colour's own spelling is kept");
    }

    @Test
    void sizeRulesWithColoursAreChecked() {
        // Every size needs a colour of the product.
        refused(() -> ProductSizes.normalize(CategoryKind.CLOTHING,
                List.of(new SizeInput("M", 1, "Rozë"), new SizeInput("L", 1), new SizeInput("M", 1, "E zezë")),
                PINK_BLACK));
        refused(() -> ProductSizes.normalize(CategoryKind.CLOTHING,
                List.of(new SizeInput("M", 1, "Rozë"), new SizeInput("M", 1, "Blu")), PINK_BLACK));
        // A (colour, size) pair appears once; the same size in two colours is fine.
        refused(() -> ProductSizes.normalize(CategoryKind.CLOTHING,
                List.of(new SizeInput("M", 1, "Rozë"), new SizeInput("m", 2, "rozë"),
                        new SizeInput("M", 1, "E zezë")), PINK_BLACK));
        // Every colour needs at least one size.
        IllegalArgumentException empty = assertThrows(IllegalArgumentException.class,
                () -> ProductSizes.normalize(CategoryKind.CLOTHING,
                        List.of(new SizeInput("M", 1, "Rozë")), PINK_BLACK));
        assertTrue(empty.getMessage().contains("E zezë"), empty.getMessage());
        refused(() -> ProductSizes.normalize(CategoryKind.CLOTHING, List.of(), PINK_BLACK));
        refused(() -> ProductSizes.normalize(CategoryKind.CLOTHING, null, PINK_BLACK));
        // Stock and value rules stay.
        refused(() -> ProductSizes.normalize(CategoryKind.CLOTHING,
                List.of(new SizeInput("M", -1, "Rozë"), new SizeInput("M", 1, "E zezë")), PINK_BLACK));
        refused(() -> ProductSizes.normalize(CategoryKind.CLOTHING,
                List.of(new SizeInput("42", 1, "Rozë"), new SizeInput("M", 1, "E zezë")), PINK_BLACK));
    }

    @Test
    void aProductWithoutColoursRefusesAColourOnASize() {
        refused(() -> ProductSizes.normalize(CategoryKind.CLOTHING, List.of(new SizeInput("M", 1, "Rozë"))));
        refused(() -> ProductSizes.normalize(CategoryKind.CLOTHING,
                List.of(new SizeInput("M", 1, "Rozë")), List.of()));
        // Blank is the same as absent.
        assertEquals(List.of(new SizeInput("M", 1)), ProductSizes.normalize(CategoryKind.CLOTHING,
                List.of(new SizeInput("M", 1, "  "))));
    }

    @Test
    void moreThanFortyRowsAreAllowedWithColoursButNotPerColour() {
        List<SizeInput> shoes = new ArrayList<>();
        for (String name : List.of("Rozë", "E zezë")) {
            for (int i = 0; i < 30; i++) shoes.add(new SizeInput(String.valueOf(15 + i * 0.5), 1, name));
        }
        assertEquals(60, ProductSizes.normalize(CategoryKind.SHOES, shoes, PINK_BLACK).size());

        for (int i = 30; i <= ProductSizes.MAX_SIZES; i++) {
            shoes.add(new SizeInput(String.valueOf(15 + i * 0.5), 1, "Rozë"));
        }
        refused(() -> ProductSizes.normalize(CategoryKind.SHOES, shoes, PINK_BLACK));
    }

    private static ProductVariant row(Product p, long id, String color, String value, int stock) {
        ProductVariant v = size(p, id, value, stock);
        v.setColor(color);
        return v;
    }

    /** Colours "E zezë" (first) and "Rozë"; a row of the removed colour "Blu" kept for a cart line. */
    private static Product dress() {
        Product p = product(CategoryKind.CLOTHING);
        p.getColors().add(ProductColor.builder().id(2L).product(p).name("Rozë").hex("#fdbec2").position(1).build());
        p.getColors().add(ProductColor.builder().id(1L).product(p).name("E zezë").hex("#000000").position(0).build());
        p.getVariants().addAll(List.of(
                row(p, 1L, "Rozë", "L", 2), row(p, 2L, "Blu", "M", 0), row(p, 3L, "E zezë", "XXXL", 1),
                row(p, 4L, "Rozë", "M", 0), row(p, 5L, "E zezë", "S", 4)));
        p.setStock(7);
        return p;
    }

    @Test
    void rowsComeByColourPositionThenSizeAndARemovedColourIsNotListed() {
        Product p = dress();
        assertEquals(List.of(5L, 3L, 4L, 1L, 2L),
                ProductSizes.sizesOf(p).stream().map(ProductVariant::getId).toList());
        assertEquals(List.of(5L, 3L, 4L, 1L),
                ProductSizes.listedSizesOf(p).stream().map(ProductVariant::getId).toList());
        assertEquals(List.of("E zezë", "Rozë"),
                ProductSizes.colorsOf(p).stream().map(ProductColor::getName).toList());
        assertTrue(ProductSizes.hasColors(p));
    }

    @Test
    void aProductWithoutColoursListsOnlyRowsWithoutAColour() {
        Product p = product(CategoryKind.CLOTHING);
        p.getVariants().addAll(List.of(size(p, 1L, "L", 1), row(p, 2L, "Rozë", "M", 0), size(p, 3L, "M", 2)));
        assertFalse(ProductSizes.hasColors(p));
        assertEquals(List.of(3L, 1L), ProductSizes.listedSizesOf(p).stream().map(ProductVariant::getId).toList());
        assertEquals(3, ProductSizes.sizesOf(p).size());
    }

    @Test
    void labelsAndOrderSnapshotsNameTheColour() {
        Product p = product(CategoryKind.CLOTHING);
        ProductVariant pink = row(p, 1L, "Rozë", "XXXL", 1);
        ProductVariant plain = size(p, 2L, "XXXL", 1);

        assertEquals("Rozë · 3XL", ProductSizes.label(pink));
        assertEquals("3XL", ProductSizes.label(plain));
        assertEquals("Rozë", ProductSizes.colorOf(pink));
        assertNull(ProductSizes.colorOf(plain));
        assertEquals("Ngjyra: Rozë · Masa: 3XL", ProductSizes.orderInfo(CategoryKind.CLOTHING, pink));
        assertEquals("Masa: 3XL", ProductSizes.orderInfo(CategoryKind.CLOTHING, plain));
        assertEquals("Ngjyra: Rozë · Numri: 42",
                ProductSizes.orderInfo(CategoryKind.SHOES, row(p, 3L, "Rozë", "42", 1)));
        assertEquals("Rozë, E zezë", ProductSizes.colorAttribute(List.of("Rozë", "E zezë")));
    }

    @Test
    void stockMessagesNameTheColour() {
        Product p = dress();
        IllegalArgumentException soldOut = assertThrows(IllegalArgumentException.class,
                () -> SizeStock.reserve(p, 4L, 1));
        assertTrue(soldOut.getMessage().contains("Rozë · M") && soldOut.getMessage().contains("ka mbaruar"),
                soldOut.getMessage());
        IllegalArgumentException tooMuch = assertThrows(IllegalArgumentException.class,
                () -> SizeStock.reserve(p, 5L, 5));
        assertTrue(tooMuch.getMessage().contains("E zezë · S") && tooMuch.getMessage().contains("mbeten 4"),
                tooMuch.getMessage());
    }

    @Test
    void stockMovesOnTheRowOfTheColourAndSize() {
        Product p = dress();
        assertEquals(5L, SizeStock.reserve(p, 5L, 3).getId());
        assertEquals(1, p.getVariants().get(4).getStock());
        assertEquals(4, p.getStock());

        assertTrue(SizeStock.restore(p, 5L, 3));
        assertEquals(7, p.getStock());

        // The row of a removed colour is still a valid cart line, sold out, and gets no stock back.
        assertEquals(2L, SizeStock.chosenSize(p, 2L).getId());
        assertFalse(SizeStock.restore(p, 2L, 1));
        assertEquals(0, p.getVariants().get(1).getStock());
        assertEquals(7, p.getStock());
    }
}
