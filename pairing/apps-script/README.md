# Pairing script setup

This is the service behind "Activate pairing". It lives in a Google Sheet in your Drive, in the same folder
as the Drive backup, and the laptop pairing page is served by the script itself.

Nothing here is deployed by the repo. You set it up once in your own Google account.

## One-time setup

1. In Drive, open the R3U Gallery folder. Create a new Google Sheet there and name it
   `R3U Phone Link pairing`.
2. In the Sheet, open **Extensions > Apps Script**. This makes the script part of the Sheet, so both stay together.
3. Replace the contents of `Code.gs` with `Code.gs` from this folder. Add an HTML file named `Page` and paste
   `Page.html`. In **Project Settings**, tick *Show appsscript.json* and paste `appsscript.json`.
4. In **Project Settings > Script properties**, add `PAIRING_SECRET` with a long random value (at least 12
   characters). Do not put the secret in the code or in chat.
5. **Deploy > New deployment > Web app**. Execute as **Me**, access **Anyone**. Copy the web app address.
   Opening that address in a laptop browser is the pairing page: bookmark it.
6. In the GitHub repository, add two Actions secrets: `GALLERY_PAIRING_URL` (the web app address) and
   `GALLERY_PAIRING_SECRET` (the same value as `PAIRING_SECRET`). Then tag a release so the app is built with them.

The Sheet creates its `Phones` and `Browsers` tabs the first time the app registers.

## Notes

- Keys and PINs are stored hashed. PINs expire after 5 minutes and wrong guesses are limited (5 per 10 minutes,
  for the whole page, since the page cannot tell visitors apart).
- If you redeploy, use **Manage deployments > Edit** on the existing one so the address stays the same.
- Test the script logic without Google: `node --test pairing/apps-script/pairing.test.mjs`.
