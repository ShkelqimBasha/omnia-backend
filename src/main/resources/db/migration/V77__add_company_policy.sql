-- Per-shop policy / rules (returns, exchanges, payment, delivery), shown to buyers.
ALTER TABLE organizations
    ADD COLUMN policy TEXT NULL;
