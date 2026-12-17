package com.omnia.backend.dto.request;

import jakarta.validation.constraints.*;
import lombok.*;

import java.math.BigDecimal;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@com.omnia.backend.dto.validation.PriceRequired
public class ProductRequest {

    @NotBlank
    private String name;

    private String description;

    /** Required and above zero unless priceOnRequest is true (checked by @PriceRequired). */
    private BigDecimal price;

    private BigDecimal discountPrice;

    /**
     * "Na shkruani për çmimin": true lists the product without a price. Then price and
     * discountPrice are not needed and whatever is sent is ignored (stored as 0.00 / null).
     * Absent or false: an ordinary product, price required.
     */
    private Boolean priceOnRequest;

    /**
     * "EUR" or "ALL": the currency the seller sets the price in. "ALL": priceLek is required,
     * discountPriceLek optional, and price / discountPrice are ignored (the server computes them
     * from the daily rate). "EUR": price / discountPrice as always. Absent (older clients): a
     * Lek-priced product stays Lek-priced when price and discountPrice are sent back unchanged,
     * otherwise the product becomes euro-priced.
     */
    private String priceCurrency;

    /** With priceCurrency "ALL": the price in Lek, above zero (checked by @PriceRequired). */
    private BigDecimal priceLek;

    /** With priceCurrency "ALL": optional discount price in Lek, above zero and below priceLek. */
    private BigDecimal discountPriceLek;

    /*
     * Required for products without sizes. For products with sizes the
     * server stores the sum of the sizes and ignores this value.
     */
    @PositiveOrZero
    private Integer stock;

    @NotNull
    private Long categoryId;

    /*
     * Temporarily optional for compatibility with
     * existing products and the current Android app.
     */
    @Positive
    private Long organizationId;

    private String brand;

    /** Category-specific fields, e.g. {"color":"E zezë"} or {"year":2018}; sizes go in "sizes". */
    private java.util.Map<String, Object> attributes;

    /** Cars only: CONTACT_ONLY (default) or CONTACT_AND_BUY. */
    private String saleMode;

    /*
     * Clothing and shoes only: the sizes with their own stock. On update the
     * list replaces the product's sizes; null leaves them unchanged.
     */
    @jakarta.validation.Valid
    @jakarta.validation.constraints.Size(
            max = com.omnia.backend.catalog.ProductSizes.MAX_SIZES * com.omnia.backend.catalog.ProductSizes.MAX_COLORS,
            message = "Too many sizes")
    private java.util.List<SizeRequest> sizes;

    /*
     * Clothing and shoes only: the colours, in display order. With colours
     * every entry of "sizes" names its colour and "sizes" must be sent in the
     * same request. On update null leaves the colours unchanged and an empty
     * list removes them. The rules are in ProductSizes.normalizeColors.
     */
    private java.util.List<ColorRequest> colors;

    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class ColorRequest {

        private String name;

        /** "#rrggbb". */
        private String hex;

        /** Optional: the product_images.id of this product's photo that shows the colour. Not on create. */
        private Long imageId;
    }

    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class SizeRequest {

        @NotBlank
        private String value;

        @NotNull
        @PositiveOrZero
        @jakarta.validation.constraints.Max(com.omnia.backend.catalog.ProductSizes.MAX_STOCK)
        private Integer stock;

        /** Name of one of "colors" for a product with colours; absent otherwise. */
        private String color;
    }
}