package com.omnia.backend.dto.validation;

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
            String template;
            if (request.getPrice() == null) {
                template = "{jakarta.validation.constraints.NotNull.message}";
            } else if (request.getPrice().signum() <= 0) {
                template = "{jakarta.validation.constraints.Positive.message}";
            } else {
                return true;
            }
            context.disableDefaultConstraintViolation();
            context.buildConstraintViolationWithTemplate(template)
                    .addPropertyNode("price")
                    .addConstraintViolation();
            return false;
        }
    }
}
