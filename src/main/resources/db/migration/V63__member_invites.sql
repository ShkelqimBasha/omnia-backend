-- Adding an existing user to a company is now an invitation the user accepts or declines.
-- invited_at is set while the invitation waits; such a row stays INACTIVE (no access) until the
-- user accepts. Existing members are untouched (NULL = not an open invitation).
ALTER TABLE organization_members ADD COLUMN invited_at DATETIME(6) NULL;
