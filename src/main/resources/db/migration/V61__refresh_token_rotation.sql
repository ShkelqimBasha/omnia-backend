-- When a refresh token was replaced by a newer one (rotation). A just-rotated token is accepted
-- for a few seconds more, so two requests renewing at the same moment do not sign the user out.
ALTER TABLE refresh_tokens ADD COLUMN rotated_at DATETIME(6) NULL;
