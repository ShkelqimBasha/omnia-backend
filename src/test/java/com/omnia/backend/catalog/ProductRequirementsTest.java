package com.omnia.backend.catalog;

import com.omnia.backend.enums.CategoryKind;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProductRequirementsTest {

    private static final String DESCRIPTION = "Bluzë pambuku me mëngë të shkurtra.";

    @AfterEach
    void off() {
        ProductRequirements.enforce(false);
    }

    @Test
    void aDescriptionOfTwentyLettersIsNeeded() {
        assertEquals(1, ProductRequirements.always(CategoryKind.GENERAL, null, null).size());
        assertEquals(1, ProductRequirements.always(CategoryKind.GENERAL, "   shkurt   ", null).size());
        assertTrue(ProductRequirements.always(CategoryKind.GENERAL, DESCRIPTION, null).isEmpty());
    }

    @Test
    void theMainFieldsOfTheCategoryAreNeeded() {
        assertEquals(List.of("Plotëso fushën \"Për\"."),
                ProductRequirements.always(CategoryKind.CLOTHING, DESCRIPTION, Map.of("color", "E zezë")));
        assertTrue(ProductRequirements.always(CategoryKind.CLOTHING, DESCRIPTION, Map.of("gender", "WOMEN")).isEmpty());
        assertEquals(2, ProductRequirements.always(CategoryKind.SHOES, DESCRIPTION, null).size());
        assertEquals(List.of("Plotëso fushën \"Lloji\"."),
                ProductRequirements.always(CategoryKind.ACCESSORIES, DESCRIPTION, Map.of()));
        assertTrue(ProductRequirements.always(CategoryKind.CAR, DESCRIPTION, null).isEmpty());
    }

    @Test
    void aNewProductNeedsStockToSell() {
        assertEquals(1, ProductRequirements.onCreate(CategoryKind.SKINCARE, 0, List.of()).size());
        assertEquals(1, ProductRequirements.onCreate(CategoryKind.ACCESSORIES, null, List.of()).size());
        assertTrue(ProductRequirements.onCreate(CategoryKind.ACCESSORIES, 1, List.of()).isEmpty());
        // Clothing and shoes: the stock is in the sizes; a plain stock does not count.
        assertEquals(1, ProductRequirements.onCreate(CategoryKind.CLOTHING, 5, List.of()).size());
        assertEquals(1, ProductRequirements.onCreate(CategoryKind.SHOES, null,
                List.of(new ProductSizes.SizeInput("41", 0))).size());
        assertTrue(ProductRequirements.onCreate(CategoryKind.CLOTHING, null,
                List.of(new ProductSizes.SizeInput("M", 0), new ProductSizes.SizeInput("L", 2))).isEmpty());
        // Cars and properties are not sold by the piece.
        assertTrue(ProductRequirements.onCreate(CategoryKind.CAR, null, List.of()).isEmpty());
    }

    @Test
    void theRuleCanBeSwitchedOff() {
        List<String> problems = List.of("Stoku duhet të jetë të paktën 1.", "Plotëso fushën \"Për\".");
        assertDoesNotThrow(() -> ProductRequirements.require(problems));
        ProductRequirements.enforce(true);
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> ProductRequirements.require(problems));
        assertEquals("Stoku duhet të jetë të paktën 1. Plotëso fushën \"Për\".", error.getMessage());
        assertDoesNotThrow(() -> ProductRequirements.require(List.of()));
    }

    @Test
    void clientsSeeTheRequiredFieldsOnlyWhenTheRuleIsOn() {
        assertFalse(field(CategoryKind.CLOTHING, "gender").required());
        ProductRequirements.enforce(true);
        assertTrue(field(CategoryKind.CLOTHING, "gender").required());
        assertFalse(field(CategoryKind.CLOTHING, "color").required());
        assertTrue(field(CategoryKind.ACCESSORIES, "accessoryType").required());
        assertTrue(field(CategoryKind.CAR, "make").required());
    }

    private static CategoryField field(CategoryKind kind, String key) {
        return ProductRequirements.fieldsFor(kind).stream().filter(f -> f.key().equals(key)).findFirst().orElseThrow();
    }
}
