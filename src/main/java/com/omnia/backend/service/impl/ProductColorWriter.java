package com.omnia.backend.service.impl;

import com.omnia.backend.catalog.ProductSizes;
import com.omnia.backend.catalog.ProductSizes.ColorInput;
import com.omnia.backend.entity.Product;
import com.omnia.backend.entity.ProductColor;
import com.omnia.backend.entity.ProductImage;
import com.omnia.backend.repository.ProductColorRepository;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Writes the colours of a product (its {@code product_colors} rows). The
 * caller holds the product's row lock, has checked the list with
 * {@link ProductSizes#normalizeColors} and writes the sizes afterwards with
 * {@link ProductSizeWriter}.
 */
@Component
public class ProductColorWriter {

    private final ProductColorRepository colorRepository;

    public ProductColorWriter(ProductColorRepository colorRepository) {
        this.colorRepository = colorRepository;
    }

    /**
     * Makes the product's colours equal to {@code colors} (already normalized),
     * in that order. A colour that stays (same name, upper/lower case aside)
     * keeps its row. An empty list removes every colour.
     *
     * @throws IllegalArgumentException when a colour's photo is not a photo of this product
     */
    public void replace(Product product, List<ColorInput> colors) {
        Map<String, ProductColor> existing = new LinkedHashMap<>();
        for (ProductColor color : product.getColors()) {
            existing.put(ProductSizes.colorKey(color.getName()), color);
        }

        // Checked before anything is written.
        List<ProductImage> images = new ArrayList<>();
        for (ColorInput color : colors) {
            images.add(imageOf(product, color));
        }

        int position = 0;
        for (ColorInput color : colors) {
            ProductImage image = images.get(position);
            ProductColor row = existing.remove(ProductSizes.colorKey(color.name()));
            if (row == null) {
                row = colorRepository.save(ProductColor.builder()
                        .product(product)
                        .name(color.name())
                        .hex(color.hex())
                        .image(image)
                        .position(position)
                        .build());
                product.getColors().add(row);
            } else {
                row.setName(color.name());
                row.setHex(color.hex());
                row.setImage(image);
                row.setPosition(position);
            }
            position++;
        }

        for (ProductColor removed : new ArrayList<>(existing.values())) {
            product.getColors().remove(removed);
            colorRepository.delete(removed);
        }
        colorRepository.flush();
    }

    private static ProductImage imageOf(Product product, ColorInput color) {
        if (color.imageId() == null) return null;
        return (product.getImages() == null ? List.<ProductImage>of() : product.getImages()).stream()
                .filter(image -> Objects.equals(image.getId(), color.imageId()))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException(
                        "Fotoja e ngjyrës " + color.name() + " nuk është foto e këtij produkti"));
    }
}
