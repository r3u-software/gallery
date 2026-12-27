# Pairing script setup

This is the back end behind "Activate pairing". It lives in a Google Sheet in your Drive, in the same folder as
the Drive backup. It serves no page: the laptop pairing page is `landing/pair.html` on the project's GitHub Pages
site, and the script only stores the Sheet rows and answers its requests.

Nothing here is deployed by the repo. You set it up once in your own Google account.

## One-time setup

1. In Drive, open the R3U Gallery folder. Create a new Google Sheet there and name it
   `R3U Phone Link pairing`.
2. In the Sheet, open **Extensions > Apps Script**. This makes the script part of the Sheet, so both stay together.
3. Replace the contents of `Code.gs` with `Code.gs` from this folder. (There is no HTML file to add.)
4. In **Project Settings > Script properties**, add `PAIRING_SECRET` with a long random value (at least 12
   characters). The property name is `PAIRING_SECRET`; the random value goes in the value box. Do not put the
   secret in the code or in chat.
5. **Deploy > New deployment > Web app**. Execute as **Me**, access **Anyone**. Copy the web app address.
6. In the GitHub repository, add two Actions secrets: `GALLERY_PAIRING_URL` (the web app address) and
   `GALLERY_PAIRING_SECRET` (the same value as `PAIRING_SECRET`). Then tag a release so the app is built with them.
   The Pages workflow also reads `GALLERY_PAIRING_URL`, so the pairing page knows where the back end is.

The Sheet creates its `Phones` and `Browsers` tabs the first time the app registers.

## What can call it

- **The phone** sends the shared secret (`PAIRING_SECRET`) with `register`, `newPin`, `listBrowsers` and
  `unpairBrowser`.
- **The laptop page** sends no secret. It calls `pair` (with the PIN), `lookup` and `unpair` (with its browser
  key). The PIN or the browser key is the credential for those.

## Notes

- Keys and PINs are stored hashed. PINs expire after 5 minutes and wrong guesses are limited (5 per 10 minutes,
  for the whole service, since it cannot tell visitors apart).
- The secret is built into the release APK, like the Drive backup secret, so treat it as protecting against
  strangers on the internet, not against someone who has the APK.
- If you change `Code.gs`, use **Deploy > Manage deployments > Edit > New version** so the address stays the same.
- Test the script logic without Google: `node --test pairing/apps-script/pairing.test.mjs`.
