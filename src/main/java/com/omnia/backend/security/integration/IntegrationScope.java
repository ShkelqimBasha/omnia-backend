package com.omnia.backend.security.integration;

/** What an integration token may do, within its one shop. */
public enum IntegrationScope {
    /** Create and change the shop's products, their prices and photos. */
    PRODUCTS_WRITE,
    /** Change stock quantities. */
    STOCK_WRITE,
    /** Read the shop's orders, including the buyers' delivery details. */
    ORDERS_READ,
    /** Move the shop's orders from one status to the next. */
    ORDERS_WRITE
}
