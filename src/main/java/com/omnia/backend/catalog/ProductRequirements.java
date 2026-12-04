package com.omnia.backend.catalog;

import com.omnia.backend.enums.CategoryKind;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * What a seller must fill in before a product can be published, on top of name, category and price:
 * a description, stock to sell, and the main fields of the category. Decided by the owner on
 * 2026-12-04, after products were published half empty.
 *
 * <p>Enforced only when {@code app.products.strict-fields} is true (the default); the switch exists so
 * the rule can be turned off without a release. Messages are shown to the seller as they are.
 */
public final class ProductRequirements {

    public static final int MIN_DESCRIPTION = 20;

    /** Category fields that become required, by kind. Cars and properties have theirs in the catalog. */
    private static final Map<CategoryKind, List<String>> REQUIRED = new EnumMap<>(CategoryKind.class);

    static {
        REQUIRED.put(CategoryKind.CLOTHING, List.of("gender"));
        REQUIRED.put(CategoryKind.SHOES, List.of("gender", "shoeType"));
        REQUIRED.put(CategoryKind.SKINCARE, List.of("productType"));
        REQUIRED.put(CategoryKind.ELECTRONICS, List.of("deviceType"));
        REQUIRED.put(CategoryKind.ACCESSORIES, List.of("accessoryType"));
    }

    private static volatile boolean enforced = false;

    private ProductRequirements() {
    }

    public static boolean enforced() {
        return enforced;
    }

    /** Set once at startup from app.products.strict-fields. */
    public static void enforce(boolean value) {
        enforced = value;
    }

    public static boolean requires(CategoryKind kind, String key) {
        return REQUIRED.getOrDefault(CategoryKind.fromNullable(kind), List.of()).contains(key);
    }

    /** The kind's fields as clients should show them: the required ones marked when the rule is on. */
    public static List<CategoryField> fieldsFor(CategoryKind kind) {
        List<CategoryField> fields = CategoryFieldCatalog.fieldsFor(kind);
        if (!enforced) return fields;
        return fields.stream().map(f -> f.required() || !requires(kind, f.key()) ? f
                : new CategoryField(f.key(), f.label(), f.type(), true, f.options(), f.unit(), f.min(), f.max(),
                        f.maxLength(), f.filterable())).toList();
    }

    /** Description and the category's main fields: checked on create and on update. */
    public static List<String> always(CategoryKind kind, String description, Map<String, Object> attributes) {
        List<String> problems = new ArrayList<>();
        String text = description == null ? "" : description.trim();
        if (text.length() < MIN_DESCRIPTION) {
            problems.add("Shkruaj një përshkrim të produktit (të paktën " + MIN_DESCRIPTION + " shkronja).");
        }
        CategoryKind k = CategoryKind.fromNullable(kind);
        for (String key : REQUIRED.getOrDefault(k, List.of())) {
            Object value = attributes == null ? null : attributes.get(key);
            if (value == null || String.valueOf(value).isBlank()) {
                String label = CategoryFieldCatalog.field(k, key).map(CategoryField::label).orElse(key);
                problems.add("Plotëso fushën \"" + label + "\".");
            }
        }
        return problems;
    }

    /**
     * Stock when a product is created: a product that goes into the cart needs at least one piece to
     * sell; clothing and shoes need at least one size with stock. Later the stock may reach 0 by selling.
     *
     * @param sizes the normalized sizes of the request (empty when none were sent)
     */
    public static List<String> onCreate(CategoryKind kind, Integer stock, List<ProductSizes.SizeInput> sizes) {
        CategoryKind k = CategoryKind.fromNullable(kind);
        if (!k.usesCart()) return List.of();
        if (ProductSizes.supportsSizes(k)) {
            int total = sizes == null ? 0 : sizes.stream().mapToInt(s -> s.stock() == null ? 0 : s.stock()).sum();
            return total >= 1 ? List.of() : List.of("Shto të paktën një masë me stok 1 ose më shumë.");
        }
        return stock != null && stock >= 1 ? List.of() : List.of("Stoku duhet të jetë të paktën 1.");
    }

    /** Throws with every problem in one message, or does nothing when the rule is off. */
    public static void require(List<String> problems) {
        if (enforced && !problems.isEmpty()) {
            throw new IllegalArgumentException(String.join(" ", problems));
        }
    }
}
