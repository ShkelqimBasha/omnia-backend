package com.omnia.backend.dto.response;

import lombok.*;

import java.math.BigDecimal;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ProductResponse {

    private Long id;

    private String name;

    private String imageUrl;

    /** All photos in gallery order (cover first); [] when the listing has none. */
    @lombok.Builder.Default
    private java.util.List<String> imageUrls = new java.util.ArrayList<>();

    private String organizationLogoUrl;

    private String description;

    private BigDecimal price;

    private BigDecimal discountPrice;

    /**
     * "Na shkruani për çmimin": the product has no price (price is 0.00, discountPrice null) and
     * cannot be bought; the buyer writes to the seller. False for an ordinary product.
     */
    private boolean priceOnRequest;

    /**
     * "EUR" or "ALL": the currency the seller set the price in. "ALL": priceLek (and
     * discountPriceLek) is the fixed amount to show in Lek, and price / discountPrice are its euro
     * value at the daily rate. "EUR": price / discountPrice are fixed and the Lek fields are null.
     */
    private String priceCurrency;

    private BigDecimal priceLek;

    private BigDecimal discountPriceLek;

    private Integer stock;

    private String brand;

    private String category;

    private Long categoryId;

    private Long organizationId;

    private String organizationName;

    /** "Shitës i verifikuar" badge. */
    private boolean organizationVerified;

    /** BUSINESS or PRIVATE ("Shitës privat"); null for products without a company. */
    private String organizationSellerType;

    private String organizationPolicy;

    private Long createdByUserId;

    private String status;

    /**
     * When the product's row last changed (createdAt when that is unknown), without a zone, like
     * the dates of the other responses. The database sets it, so the answers to create and update
     * may hold null or the previous value; reading the product gives the current one.
     */
    private java.time.LocalDateTime updatedAt;

    /** GENERAL, CLOTHING, SHOES, SKINCARE, CAR or PROPERTY. */
    private String categoryKind;

    private java.util.Map<String, Object> attributes;

    /** Fields of the category with the listing's values and Albanian labels, ready to show. */
    private java.util.List<AttributeView> attributeDetails;

    /** Cars only: CONTACT_ONLY or CONTACT_AND_BUY. */
    private String saleMode;

    /** True when the listing can go into the cart and be paid online. */
    private boolean purchasable;

    /** "Kontakto" / "Kontakto shitësin". */
    private boolean contactEnabled;

    /** "Kërko vizitë". */
    private boolean visitRequestEnabled;

    /** Seller contact, only on listings that offer contact. */
    private String sellerPhone;
    private String sellerEmail;

    /** Clothing and shoes: the colours in display order; [] when the product has none. */
    @Builder.Default
    private java.util.List<ColorView> colors = java.util.List.of();

    /**
     * Clothing and shoes: the sizes, each with its own stock; [] otherwise. With
     * colours there is one entry per (colour, size), by colour and then size order.
     */
    @Builder.Default
    private java.util.List<SizeView> sizes = java.util.List.of();

    /** True when the buyer must choose one of {@link #sizes} before adding to the cart. */
    private boolean sizeRequired;

    /** Average of the visible reviews (1–5, two decimals); null when there are none. */
    private BigDecimal averageRating;

    /** Number of visible reviews. */
    private long reviewCount;

    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class SizeView {
        /** product_variants.id, sent back as variantId in the cart and checkout. */
        private Long id;
        private String value;
        /** "Rozë · M" when the entry has a colour, else the plain size label; older apps show it as is. */
        private String label;
        /** The plain size label: "M", "3XL", "42.5". */
        private String sizeLabel;
        /** Name of the entry's colour (one of the product's colors); null without colours. */
        private String color;
        private Integer stock;
    }

    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class ColorView {
        private String name;
        /** "#rrggbb". */
        private String hex;
        /** The photo that shows the colour, same text as its entry in imageUrls; null when none is linked. */
        private String imageUrl;
    }

    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class AttributeView {
        private String key;
        private String label;
        private Object value;
        private String displayValue;
    }
}