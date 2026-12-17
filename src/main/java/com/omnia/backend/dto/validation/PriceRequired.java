package com.omnia.backend.dto.validation;

import com.omnia.backend.catalog.LekPricing;
import com.omnia.backend.dto.request.ProductRequest;
import jakarta.validation.Constraint;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;
import jakarta.validation.Payload;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * The price of a product request: required and above zero, unless the product is listed
 * "price on request". Reported on the field {@code price} with the messages of
 * {@code @NotNull} and {@code @Positive}, exactly as those annotations on the field did.
 * With {@code priceCurrency} "ALL" the same holds for {@code priceLek} instead, and
 * {@code price} is not needed.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Constraint(validatedBy = PriceRequired.Validator.class)
public @interface PriceRequired {

    String message() default "{jakarta.validation.constraints.NotNull.message}";

    Class<?>[] groups() default {};

    Class<? extends Payload>[] payload() default {};

    class Validator implements ConstraintValidator<PriceRequired, ProductRequest> {

        @Override
        public boolean isValid(ProductRequest request, ConstraintValidatorContext context) {
            if (request == null || Boolean.TRUE.equals(request.getPriceOnRequest())) {
                return true;
            }
            String currency = request.getPriceCurrency();
            if (currency != null && !LekPricing.EUR.equals(currency) && !LekPricing.ALL.equals(currency)) {
                return violation(context, "priceCurrency", "must be EUR or ALL");
            }
            if (LekPricing.ALL.equals(currency)) {
                return lekValid(request, context);
            }
            String template;
            if (request.getPrice() == null) {
                template = "{jakarta.validation.constraints.NotNull.message}";
            } else if (request.getPrice().signum() <= 0) {
                template = "{jakarta.validation.constraints.Positive.message}";
            } else {
                return true;
            }
            return violation(context, "price", template);
        }

        /** A price in Lek: priceLek above zero, discountPriceLek (optional) above zero and below it. */
        private static boolean lekValid(ProductRequest request, ConstraintValidatorContext context) {
            java.math.BigDecimal price = request.getPriceLek();
            if (price == null) {
                return violation(context, "priceLek", "{jakarta.validation.constraints.NotNull.message}");
            }
            price = price.setScale(2, java.math.RoundingMode.HALF_UP);
            if (price.signum() <= 0) {
                return violation(context, "priceLek", "{jakarta.validation.constraints.Positive.message}");
            }
            if (price.compareTo(LekPricing.MAX_LEK) > 0) {
                return violation(context, "priceLek", "must be less than or equal to " + LekPricing.MAX_LEK);
            }
            java.math.BigDecimal discount = request.getDiscountPriceLek();
            if (discount == null) {
                return true;
            }
            discount = discount.setScale(2, java.math.RoundingMode.HALF_UP);
            if (discount.signum() <= 0) {
                return violation(context, "discountPriceLek", "{jakarta.validation.constraints.Positive.message}");
            }
            if (discount.compareTo(price) >= 0) {
                return violation(context, "discountPriceLek", "must be less than priceLek");
            }
            return true;
        }

        private static boolean violation(ConstraintValidatorContext context, String field, String template) {
            context.disableDefaultConstraintViolation();
            context.buildConstraintViolationWithTemplate(template)
                    .addPropertyNode(field)
                    .addConstraintViolation();
            return false;
        }
    }
}
