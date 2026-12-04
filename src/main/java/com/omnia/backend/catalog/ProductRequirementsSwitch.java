package com.omnia.backend.catalog;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Turns {@link ProductRequirements} on at startup unless app.products.strict-fields=false. */
@Component
public class ProductRequirementsSwitch {

    public ProductRequirementsSwitch(@Value("${app.products.strict-fields:true}") boolean strict) {
        ProductRequirements.enforce(strict);
    }
}
