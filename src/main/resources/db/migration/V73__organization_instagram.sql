-- Instagram name of a shop (without "@"), shown on its pages. Until now it was read from the description.
ALTER TABLE organizations ADD COLUMN instagram VARCHAR(30) NULL;
