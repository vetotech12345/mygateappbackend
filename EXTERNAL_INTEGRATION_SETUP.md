# SafeGate external integrations: setup

What must be created outside the code before launch, and where each value goes. Variable names are explained in
[ENVIRONMENT_VARIABLES.md](ENVIRONMENT_VARIABLES.md).

Updated 2026-12-11 (Part 1).

| Integration | Needed for | Code status | Verified against the real service? |
|---|---|---|---|
| SMS: MSG91 or Fast2SMS (DLT) | OTP sign-in | Done | **No** (no account yet). Tested against HTTP stubs. |
| Firebase Cloud Messaging | Push notifications | Done | **No** (no project yet). Tested with a mocked Firebase SDK. |
| Razorpay (one platform account) | Online maintenance and parking payments | Done, off by default | **No** (no keys yet). Tested against a Razorpay HTTP stub. |
| Google Play Console | Android release | Build ready | Not started (manual, by the owner) |
| Apple Developer / App Store | iOS release | Not built | Not started (needs a Mac), see the Flutter repo's `IOS_RELEASE_CHECKLIST.md` |
| Hostinger VPS, DNS, TLS | Hosting | Done before Part 1 | See `deploy/README.md` |

Until each one is configured, the app still works: without SMS, use `OTP_TEST_NUMBERS` for a closed test; without
Firebase, notifications stay in the app's notification list; without Razorpay, residents pay at the office (cash and UPI
recorded by the office).

---

## 1. SMS for OTP (India, DLT)

Indian operators deliver only SMS whose sender header and text are registered on DLT. SafeGate generates and checks the
OTP itself; the provider only delivers the text.

1. **DLT registration** (any operator portal: Jio, Airtel, Vi, BSNL), as the business that sends the SMS:
   - Principal Entity registration (company documents), then a **header** (sender id, 6 letters, e.g. `SFGATE`).
   - A **content template** of type "Service implicit" / OTP, with two variables, in this order: the code and the
     minutes. Example: `{#var#} is your SafeGate login code. It is valid for {#var#} minutes. Do not share it.`
   - Note the template's DLT id.
2. **Provider account**, either one:
   - **MSG91**: create a Flow / SMS template that uses the DLT template, with the variables `##otp##` and `##minutes##`.
     Settings: `SMS_PROVIDER=msg91`, `SMS_API_KEY` = auth key, `SMS_TEMPLATE_ID` = MSG91 template id. The server calls
     `POST https://control.msg91.com/api/v5/flow`.
   - **Fast2SMS**: add the header and the DLT template in the Fast2SMS DLT manager.
     Settings: `SMS_PROVIDER=fast2sms`, `SMS_API_KEY` = authorization key, `SMS_SENDER_ID` = header,
     `SMS_TEMPLATE_ID` = DLT message id, `SMS_ROUTE=dlt`. The server calls `POST https://www.fast2sms.com/dev/bulkV2`
     with `variables_values = code|minutes`. (`SMS_ROUTE=otp` uses Fast2SMS's own OTP text and needs no header or
     template; check that it is allowed for your account.) Fast2SMS sends to +91 numbers only.
3. **Server**: GitHub variable `SAFEGATE_SMS_PROVIDER` (`msg91` / `fast2sms`; when unset the deploy uses `twilio`),
   `SAFEGATE_SMS_TEMPLATE_ID`, `SAFEGATE_SMS_ROUTE`; secrets `SAFEGATE_SMS_API_KEY`, `SAFEGATE_SMS_SENDER_ID`.
4. **Check after deploy**: request an OTP for your own number; the backend log shows the delivery result (numbers masked).
   When the provider refuses or does not answer, the code is discarded and the app shows "We couldn't send the code right
   now. Please try again shortly." (`OTP_DELIVERY_FAILED`, HTTP 503).
5. **App review numbers**: Google's reviewers cannot receive your SMS. Give them a demo number through
   `SAFEGATE_OTP_TEST_NUMBERS` + `SAFEGATE_OTP_TEST_CODE` (secrets, at most 10 numbers).

Never enable `OTP_BYPASS_ENABLED` on the production server (it lets anyone sign in as anyone with one code).

## 2. Firebase Cloud Messaging (push)

1. Create a Firebase project (console.firebase.google.com).
2. **Android app**: add an Android app with package name **`com.safegate.app`** (permanent). Download
   `google-services.json`:
   - local builds: copy it to `android/app/google-services.json` in the Flutter project (git-ignored);
   - CI: paste its content into the Flutter repo secret `GOOGLE_SERVICES_JSON` (the release build then also gets
     `--dart-define=ENABLE_PUSH=true`).
   Without the file the app builds and runs without push.
3. **Backend**: Project settings → Service accounts → Generate new private key. Store the JSON base64-encoded in the
   backend repo secret `SAFEGATE_FIREBASE_JSON_B64` (`base64 -w0 key.json`). The deploy checks it is JSON, writes it
   to `/opt/safegate-be/secrets/firebase-service-account.json` (mounted read-only in the container at
   `/run/secrets/safegate/`, where `FIREBASE_CREDENTIALS_PATH` points) and sets `PUSH_PROVIDER=firebase`.
4. **iOS** (when built): upload an APNs authentication key to Firebase (Project settings → Cloud Messaging) and add the
   iOS app; see the Flutter repo's `IOS_RELEASE_CHECKLIST.md`.
5. **Check after deploy**: sign in on a phone as a resident and allow notifications, then send a test from Profile →
   settings (`POST /api/v1/notifications/test`, a push to the caller's own devices) or have a guard register a visitor
   for that flat. The notification history shows `pushStatus` (`SENT`, `FAILED`, `SKIPPED` = no device).

How it behaves: one user can have several devices; tokens are registered after sign-in and removed at sign-out; tokens
Firebase reports as invalid are removed; failed sends are retried with back-off (5 attempts). SOS alerts use the Android
channel `emergency_alerts` (alarm sound, lock screen), everything else `gate_updates`; Android 13+ asks for the
notification permission.

## 3. Razorpay (online payments)

**Model (owner decision, 2026-12-07): one platform Razorpay account.** All online payments of all societies are
collected in SafeGate's own Razorpay account. Passing the money on to each society happens outside the app.

Before enabling live payments, the owner must confirm (the master prompt requires it, and the server enforces it with
`PAYMENTS_LIVE_CONFIRMED`):
- merchant onboarding (KYC) of the platform account is complete and the business category allows collecting society
  maintenance and parking charges on behalf of societies;
- the settlement agreement with each society: when and how collected money is paid out, fees, and refunds;
- accounting: the office sees every online payment of its society in the transaction history
  (`GET /api/v1/payments/online/orders?society=true`, office roles) for its payouts.

Setup:
1. In the Razorpay dashboard, **test mode** first: create API keys (`rzp_test_...`).
2. **Webhook**: Settings → Webhooks → add `https://<API_DOMAIN>/api/v1/payments/razorpay/webhook` with a secret, events
   `payment.authorized`, `payment.captured`, `payment.failed`, `order.paid`, `refund.created`, `refund.processed`,
   `refund.failed`.
3. **Server**: GitHub variable `SAFEGATE_PAYMENT_PROVIDER=razorpay`; secrets `SAFEGATE_RAZORPAY_KEY_ID`,
   `SAFEGATE_RAZORPAY_KEY_SECRET`, `SAFEGATE_RAZORPAY_WEBHOOK_SECRET`. The key secret never reaches the app; the app gets
   the key id and order from the server.
4. **Test on a phone with test keys**: pay a bill with Razorpay's test card / UPI, a failed payment and a closed
   checkout; check that the bill is marked paid only after the server confirmed the payment, and that the webhook
   arrives (Razorpay dashboard → Webhooks → deliveries).
5. **Live**: replace the keys with `rzp_live_...` and set `SAFEGATE_PAYMENTS_LIVE_CONFIRMED=true`. Without it the backend
   refuses to start with live keys.

How it behaves: the server computes every amount (bill balance, parking charge); a payment counts only after the server
verified the checkout signature and fetched the payment from Razorpay, or received a signature-verified webhook, or the
reconciliation job (every 5 minutes) found it. Authorized payments are captured by the server if the account does not
capture automatically. Money that arrives for a bill already settled meanwhile is kept as `NEEDS_REFUND` for the office
to refund (refund API; the dashboard screen is listed in `REACT_ADMIN_PENDING_TASKS.md`). Cash and UPI recorded by the
office keep working as before.

## 4. Google Play

Manual, by the owner (the app is never published automatically). Details in the Flutter repo's
`ANDROID_RELEASE_CHECKLIST.md`: developer account, app `com.safegate.app`, Play App Signing with an upload key kept out
of git, privacy policy URL, data safety form, permission declarations (camera, notifications; Razorpay's SDK adds NFC and
READ_BASIC_PHONE_STATE), a reviewer test number, internal testing track first.
