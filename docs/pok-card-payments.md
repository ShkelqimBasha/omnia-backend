# Card, Apple Pay and Google Pay (POK)

Checkout through [POK Payments](https://docs.pokpay.io). The buyer pays in POK's form on the web page.
The keys stay on the backend. The web only ever gets the POK order ID.

## Turning it on (staging first)

1. Create the credentials file **on the server**, readable only by the deploy user. Do not commit it,
   and do not paste it into chat:

   ```json
   {
     "environment": "staging",
     "keyId": "…from POK Business Panel → E-payments → API Keys…",
     "keySecret": "…",
     "merchantId": "…shown next to the API keys…",
     "webhookSecret": "…signing secret from the webhook configuration…"
   }
   ```

   Path: `/etc/omnia/pok-staging.json` (`chmod 600`).

2. Add the following to the backend service in `/opt/omnia/backend/docker-compose.override.yml`:

   ```yaml
   environment:
     OMNIA_POK_ENABLED: "true"
     OMNIA_POK_ENVIRONMENT: staging
     OMNIA_POK_CREDENTIALS_FILE: /run/secrets/pok.json
     OMNIA_POK_PUBLIC_BASE: https://api.myomniaapp.com
     OMNIA_POK_WEB_RETURN_URL: https://myomniaapp.com/pagesa/karte
   volumes:
     - /etc/omnia/pok-staging.json:/run/secrets/pok.json:ro
   ```

3. Restart the backend. `GET /api/pok/config` should then report `{"enabled":true,"environment":"staging"}`.

The gateway stays **off** in any of these cases:
- the setting and the file disagree on the environment;
- a field is missing;
- the public base is not https.

When it is off, the web hides card payment.

## Going live

Ask POK to enable **Apple Pay / Google Pay** for the merchant account. Wallet buttons need HTTPS.

Then do the following:
1. Create production keys.
2. Write `/etc/omnia/pok-production.json` with `"environment": "production"`.
3. Set `OMNIA_POK_ENVIRONMENT: production`.
4. Make one real low-value payment and refund it.

Card checkouts are tied to their environment. A staging checkout is never sent to production, and the reverse holds too.

## How it works

| Step | Where |
|---|---|
| Reserve the cart (orders PENDING, stock taken), payments `CARD`, create an auto-capture POK order | `POST /api/pok/checkouts/{key}` |
| Buyer pays in POK's form (cards, Apple Pay, Google Pay, 3-D Secure) | web |
| Settle from POK's own answer, never from the browser | `POST /api/pok/checkouts/{id}/sync`, signed `POST /api/pok/webhook` |
| Cancel unpaid: POK first, then orders and stock | `POST /api/pok/checkouts/{id}/abandon` |
| Expired unpaid orders (POK sends no event) release their stock | scheduled every 10 minutes |

These cases are handled automatically:
- **Refunds** made in the POK Business Panel arrive by webhook. A full refund marks the payments `REFUNDED`.
- **Partial refunds** move the checkout to `REVIEW`.
- Either kind of refund records what already paid-out sellers owe back.

An amount, currency or reference that doesn't match moves the checkout to `REVIEW` and pays nothing.
