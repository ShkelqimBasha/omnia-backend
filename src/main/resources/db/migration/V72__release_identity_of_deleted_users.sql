-- Accounts deleted from the admin panel kept their e-mail, username and Google identity.
-- The rows are hidden (deleted_at), but the unique keys still held, so the same person could
-- not register again. Release them, as the self-service delete has always done.
UPDATE users
SET email = CONCAT('deleted-', id, '@deleted.omnia.invalid'),
    username = CONCAT('deleted_', id),
    first_name = 'Përdorues',
    last_name = 'i fshirë',
    phone = NULL,
    google_uid34 = NULL,
    email_verified = 0
WHERE deleted_at IS NOT NULL
  AND email NOT LIKE 'deleted-%@deleted.omnia.invalid';
