package com.omnia.backend.catalog;

import com.omnia.backend.entity.ProductVariant;
import com.omnia.backend.enums.CategoryKind;

import java.math.BigDecimal;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Sizes of clothing and shoe listings. Each size is a {@code product_variants}
 * row named {@link #VARIANT_NAME} with its own stock; the product's stock is
 * the sum of its sizes.
 *
 * <p>A product may also list colours ({@code product_colors}). Its sizes are
 * then one row per (colour, size): the row carries the colour's name in
 * {@code color}. A row without a colour has {@code color = ""}.
 */
public final class ProductSizes {

    public static final String VARIANT_NAME = "SIZE";

    public static final int MAX_SIZES = 40;

    public static final int MAX_STOCK = 1_000_000;

    private static final BigDecimal SHOE_MIN = new BigDecimal("15");
    private static final BigDecimal SHOE_MAX = new BigDecimal("50");
    private static final BigDecimal TWO = new BigDecimal("2");

    /** Clothing sizes in display order, value to label. */
    private static final Map<String, String> CLOTHING = new LinkedHashMap<>();

    static {
        CLOTHING.put("XS", "XS");
        CLOTHING.put("S", "S");
        CLOTHING.put("M", "M");
        CLOTHING.put("L", "L");
        CLOTHING.put("XL", "XL");
        CLOTHING.put("XXL", "XXL");
        CLOTHING.put("XXXL", "3XL");
        CLOTHING.put("ONE_SIZE", "Një masë");
    }

    private ProductSizes() {
    }

    public static final int MAX_COLORS = 12;

    public static final int MAX_COLOR_NAME = 40;

    /** Between the colour and the size in a label: "Rozë · M". */
    public static final String COLOR_SEPARATOR = " · ";

    private static final java.util.regex.Pattern HEX = java.util.regex.Pattern.compile("#[0-9a-fA-F]{6}");

    /** A requested size: value, stock and, for a product with colours, the colour's name. */
    public record SizeInput(String value, Integer stock, String color) {

        /** A size of a product without colours. */
        public SizeInput(String value, Integer stock) {
            this(value, stock, null);
        }
    }

    /** A requested colour: name, "#rrggbb" and optionally the product photo that shows it. */
    public record ColorInput(String name, String hex, Long imageId) {
    }

    public static boolean supportsSizes(CategoryKind kind) {
        CategoryKind k = CategoryKind.fromNullable(kind);
        return k == CategoryKind.CLOTHING || k == CategoryKind.SHOES;
    }

    public static boolean isSize(ProductVariant variant) {
        return variant != null && VARIANT_NAME.equals(variant.getVariantName());
    }

    /**
     * Every SIZE variant of a clothing or shoe product, by colour position and
     * then size order; empty for every other product. Stock is kept on these
     * rows. See {@link #listedSizesOf} for the ones a buyer chooses from.
     */
    public static List<ProductVariant> sizesOf(com.omnia.backend.entity.Product product) {
        if (product == null) return List.of();
        CategoryKind kind = ListingRules.kindOf(product);
        if (!supportsSizes(kind) || product.getVariants() == null) return List.of();
        Map<String, Integer> positions = colorPositions(product);
        return product.getVariants().stream().filter(ProductSizes::isSize)
                .sorted(Comparator
                        .comparingInt((ProductVariant v) -> colorRank(positions, v))
                        .thenComparing(order(kind)))
                .toList();
    }

    /**
     * The sizes shown on the product: with colours, the rows of its colours;
     * without, the rows that have no colour. A row left behind for an open
     * cart line when the seller removed its colour (or added colours to a
     * product that had none) is not listed; it stays sold out.
     */
    public static List<ProductVariant> listedSizesOf(com.omnia.backend.entity.Product product) {
        List<ProductVariant> sizes = sizesOf(product);
        if (sizes.isEmpty()) return sizes;
        Map<String, Integer> positions = colorPositions(product);
        return sizes.stream()
                .filter(v -> positions.isEmpty()
                        ? colorOf(v) == null
                        : positions.containsKey(colorKey(v.getColor())))
                .toList();
    }

    /** The product's colours in display order; empty when it has none. */
    public static List<com.omnia.backend.entity.ProductColor> colorsOf(
            com.omnia.backend.entity.Product product) {
        if (product == null || product.getColors() == null) return List.of();
        return product.getColors().stream()
                .sorted(Comparator
                        .comparingInt((com.omnia.backend.entity.ProductColor c) ->
                                c.getPosition() == null ? 0 : c.getPosition())
                        .thenComparing(com.omnia.backend.entity.ProductColor::getId,
                                Comparator.nullsLast(Comparator.naturalOrder())))
                .toList();
    }

    public static boolean hasColors(com.omnia.backend.entity.Product product) {
        return product != null && product.getColors() != null && !product.getColors().isEmpty();
    }

    /** The colour of a size row, or null when it has none. */
    public static String colorOf(ProductVariant variant) {
        if (variant == null || variant.getColor() == null || variant.getColor().isBlank()) return null;
        return variant.getColor();
    }

    /** Colour names are the same when they differ only by upper/lower case or outer spaces. */
    public static String colorKey(String name) {
        return name == null ? "" : name.trim().toLowerCase(Locale.ROOT);
    }

    /** The value of the listing field "color" for these colours: the names joined with ", ". */
    public static String colorAttribute(List<String> names) {
        return String.join(", ", names);
    }

    private static Map<String, Integer> colorPositions(com.omnia.backend.entity.Product product) {
        Map<String, Integer> positions = new LinkedHashMap<>();
        for (com.omnia.backend.entity.ProductColor color : colorsOf(product)) {
            positions.putIfAbsent(colorKey(color.getName()), positions.size());
        }
        return positions;
    }

    /** Rows without a colour first, then by colour position, rows of a removed colour last. */
    private static int colorRank(Map<String, Integer> positions, ProductVariant variant) {
        if (colorOf(variant) == null) return -1;
        return positions.getOrDefault(colorKey(variant.getColor()), Integer.MAX_VALUE);
    }

    /** Sizes of a product's variants, in display order for the kind. */
    public static List<ProductVariant> sizesOf(CategoryKind kind, List<ProductVariant> variants) {
        if (variants == null) return List.of();
        return variants.stream().filter(ProductSizes::isSize)
                .sorted(order(kind))
                .toList();
    }

    public static Comparator<ProductVariant> order(CategoryKind kind) {
        return Comparator.comparing(v -> sortKey(kind, v.getVariantValue()));
    }

    /**
     * The canonical stored value for a size of this kind, or an
     * {@link IllegalArgumentException} when the value is not allowed.
     * Clothing: one of XS…XXXL, ONE_SIZE (case-insensitive; "3XL" is accepted for XXXL).
     * Shoes: 15–50 in steps of 0.5, written "38" or "42.5" (a comma is accepted).
     */
    public static String normalizeValue(CategoryKind kind, String raw) {
        CategoryKind k = CategoryKind.fromNullable(kind);
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("Masa nuk mund të jetë bosh");
        }
        String text = raw.trim();
        if (k == CategoryKind.CLOTHING) {
            String code = text.toUpperCase(Locale.ROOT).replace(' ', '_');
            if ("3XL".equals(code)) code = "XXXL";
            if (!CLOTHING.containsKey(code)) {
                throw new IllegalArgumentException("Masë e pavlefshme për veshje: " + text);
            }
            return code;
        }
        if (k == CategoryKind.SHOES) {
            BigDecimal number;
            try {
                number = new BigDecimal(text.replace(',', '.'));
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("Numër i pavlefshëm për këpucë: " + text);
            }
            boolean halfStep = number.multiply(TWO).stripTrailingZeros().scale() <= 0;
            if (number.compareTo(SHOE_MIN) < 0 || number.compareTo(SHOE_MAX) > 0 || !halfStep) {
                throw new IllegalArgumentException("Numër i pavlefshëm për këpucë: " + text);
            }
            return number.stripTrailingZeros().toPlainString();
        }
        throw new IllegalArgumentException("Kjo kategori nuk ka masa");
    }

    /** Most sizes a catalog search may ask for at once. */
    public static final int MAX_FILTER_SIZES = 20;

    /**
     * Sizes for a catalog search, from {@code sizes=M,L} or {@code sizes=42,42.5}:
     * trimmed, upper-case clothing codes ("3XL" becomes XXXL), shoe numbers
     * without trailing zeros. Anything that cannot be a size is dropped.
     */
    public static java.util.List<String> parseFilter(String raw) {
        java.util.List<String> out = new java.util.ArrayList<>();
        if (raw == null || raw.isBlank()) return out;
        for (String part : raw.split("[,;]")) {
            String text = part.trim().toUpperCase(Locale.ROOT).replace(' ', '_');
            if (text.isEmpty() || text.length() > 10) continue;
            if ("3XL".equals(text)) text = "XXXL";
            String value;
            if (CLOTHING.containsKey(text)) {
                value = text;
            } else {
                try {
                    BigDecimal number = new BigDecimal(text.replace(',', '.'));
                    if (number.compareTo(SHOE_MIN) < 0 || number.compareTo(SHOE_MAX) > 0) continue;
                    value = number.stripTrailingZeros().toPlainString();
                } catch (NumberFormatException e) {
                    continue;
                }
            }
            if (!out.contains(value)) out.add(value);
            if (out.size() == MAX_FILTER_SIZES) break;
        }
        return out;
    }

    /** Display label: "3XL" for XXXL, "Një masë" for ONE_SIZE, the number for shoes. */
    public static String label(String value) {
        if (value == null) return null;
        return CLOTHING.getOrDefault(value, value);
    }

    /** Label of a size row: "Rozë · M" when it has a colour, else the plain size label. */
    public static String label(ProductVariant variant) {
        if (variant == null) return null;
        String size = label(variant.getVariantValue());
        String color = colorOf(variant);
        return color == null ? size : color + COLOR_SEPARATOR + size;
    }

    /**
     * Snapshot of a size row for the order line: "Ngjyra: Rozë · Masa: M" when
     * it has a colour, else as {@link #orderInfo(CategoryKind, String)}.
     */
    public static String orderInfo(CategoryKind kind, ProductVariant variant) {
        if (variant == null) return null;
        String size = orderInfo(kind, variant.getVariantValue());
        String color = colorOf(variant);
        return color == null ? size : "Ngjyra: " + color + COLOR_SEPARATOR + size;
    }

    /** Snapshot stored on the order line: "Masa: M" (clothing) or "Numri: 42.5" (shoes). */
    public static String orderInfo(CategoryKind kind, String value) {
        if (value == null) return null;
        String prefix = CategoryKind.fromNullable(kind) == CategoryKind.SHOES
                ? "Numri: " : "Masa: ";
        return prefix + label(value);
    }

    /**
     * Validates the requested colours of a product of this kind and returns
     * them in the same order with trimmed names and lower-case hex codes.
     * Null or empty means no colours.
     */
    public static List<ColorInput> normalizeColors(CategoryKind kind, List<ColorInput> colors) {
        if (colors == null || colors.isEmpty()) return List.of();
        if (!supportsSizes(kind)) {
            throw new IllegalArgumentException("Ngjyrat lejohen vetëm për veshje dhe këpucë");
        }
        if (colors.size() > MAX_COLORS) {
            throw new IllegalArgumentException("Të shumtën " + MAX_COLORS + " ngjyra për produkt");
        }
        Set<String> seen = new HashSet<>();
        List<ColorInput> out = new java.util.ArrayList<>();
        for (ColorInput color : colors) {
            String name = color == null || color.name() == null ? "" : color.name().trim();
            if (name.isEmpty()) {
                throw new IllegalArgumentException("Emri i ngjyrës nuk mund të jetë bosh");
            }
            if (name.length() > MAX_COLOR_NAME) {
                throw new IllegalArgumentException(
                        "Emri i ngjyrës është shumë i gjatë (të shumtën " + MAX_COLOR_NAME + " shkronja): " + name);
            }
            if (!seen.add(colorKey(name))) {
                throw new IllegalArgumentException("Ngjyra përsëritet: " + name);
            }
            String hex = color.hex() == null ? "" : color.hex().trim();
            if (!HEX.matcher(hex).matches()) {
                throw new IllegalArgumentException(
                        "Kod i pavlefshëm për ngjyrën " + name + ": përdor formën #rrggbb");
            }
            if (color.imageId() != null && color.imageId() <= 0) {
                throw new IllegalArgumentException("Foto e pavlefshme për ngjyrën " + name);
            }
            out.add(new ColorInput(name, hex.toLowerCase(Locale.ROOT), color.imageId()));
        }
        return List.copyOf(out);
    }

    /**
     * Validates a requested list of sizes for a product of this kind without
     * colours and returns it with canonical values, in display order.
     */
    public static List<SizeInput> normalize(CategoryKind kind, List<SizeInput> sizes) {
        return normalize(kind, sizes, List.of());
    }

    /**
     * Validates a requested list of sizes for a product of this kind with the
     * given colours (already normalized; empty for a product without colours)
     * and returns it with canonical values, by colour and then size order.
     *
     * <p>With colours every size names one of them (upper/lower case does not
     * matter; the colour's own spelling is returned), a (colour, size) pair
     * appears once and every colour has at least one size. Without colours a
     * size must not name one.
     */
    public static List<SizeInput> normalize(CategoryKind kind, List<SizeInput> sizes,
                                            List<ColorInput> colors) {
        boolean colored = colors != null && !colors.isEmpty();
        if (sizes == null || sizes.isEmpty()) {
            if (colored) {
                throw new IllegalArgumentException("Çdo ngjyrë duhet të ketë të paktën një masë");
            }
            return List.of();
        }
        if (!supportsSizes(kind)) {
            throw new IllegalArgumentException("Masat lejohen vetëm për veshje dhe këpucë");
        }
        if (!colored && sizes.size() > MAX_SIZES) {
            throw new IllegalArgumentException("Të shumtën " + MAX_SIZES + " masa për produkt");
        }
        Map<String, String> names = new LinkedHashMap<>();
        List<String> order = new java.util.ArrayList<>();
        if (colored) {
            for (ColorInput color : colors) {
                names.put(colorKey(color.name()), color.name());
                order.add(colorKey(color.name()));
            }
        }
        Map<String, Integer> perColor = new java.util.HashMap<>();
        Set<String> seen = new HashSet<>();
        List<SizeInput> out = sizes.stream().map(size -> {
            if (size == null) throw new IllegalArgumentException("Masa nuk mund të jetë bosh");
            String value = normalizeValue(kind, size.value());
            String color = null;
            boolean sent = size.color() != null && !size.color().isBlank();
            if (colored) {
                if (!sent) {
                    throw new IllegalArgumentException("Zgjidh ngjyrën për masën " + label(value));
                }
                color = names.get(colorKey(size.color()));
                if (color == null) {
                    throw new IllegalArgumentException(
                            "Ngjyrë e panjohur për masën " + label(value) + ": " + size.color().trim());
                }
                if (perColor.merge(colorKey(color), 1, Integer::sum) > MAX_SIZES) {
                    throw new IllegalArgumentException(
                            "Të shumtën " + MAX_SIZES + " masa për ngjyrë: " + color);
                }
            } else if (sent) {
                throw new IllegalArgumentException(
                        "Ky produkt nuk ka ngjyra: hiq ngjyrën nga masa " + label(value));
            }
            String shown = color == null ? label(value) : color + COLOR_SEPARATOR + label(value);
            if (!seen.add(colorKey(color) + '\u0000' + value)) {
                throw new IllegalArgumentException("Masa përsëritet: " + shown);
            }
            Integer stock = size.stock();
            if (stock == null || stock < 0 || stock > MAX_STOCK) {
                throw new IllegalArgumentException(
                        "Sasia për masën " + shown + " duhet të jetë 0–" + MAX_STOCK);
            }
            return new SizeInput(value, stock, color);
        }).sorted(Comparator
                .comparingInt((SizeInput s) -> order.indexOf(colorKey(s.color())))
                .thenComparing(s -> sortKey(kind, s.value()))).toList();
        if (colored) {
            for (ColorInput color : colors) {
                if (!perColor.containsKey(colorKey(color.name()))) {
                    throw new IllegalArgumentException("Ngjyra " + color.name() + " nuk ka asnjë masë");
                }
            }
        }
        return out;
    }

    public static int totalStock(List<ProductVariant> sizes) {
        return sizes.stream().mapToInt(v -> v.getStock() == null ? 0 : v.getStock()).sum();
    }

    private static String sortKey(CategoryKind kind, String value) {
        if (value == null) return "";
        int index = 0;
        for (String code : CLOTHING.keySet()) {
            if (code.equals(value)) return String.format("A%03d", index);
            index++;
        }
        try {
            // Shoe sizes: numeric order, as a fixed-width key (max 50.5 -> "B0505").
            BigDecimal number = new BigDecimal(value);
            return String.format("B%04d", number.multiply(BigDecimal.TEN).intValue());
        } catch (NumberFormatException e) {
            return "C" + value;
        }
    }
}
