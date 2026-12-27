# Pairing design (proposal)

Goal: a laptop browser finds and opens the phone's dashboard by itself, with no QR code and no copied link.
Everything here is a proposal. Nothing is built until the open questions at the end are answered.

## How it works

1. **Activate (phone).** The app creates a random device id once (not a hardware id) and a device key.
   It sends its current local address and port to the owner's Apps Script, which returns a 6-digit PIN
   that expires in 5 minutes.
2. **Pair (laptop).** The owner types the PIN on the pairing page. The script checks it, creates a long-lived
   browser key, stores only its hash, and gives the key to the browser once.
3. **Connect (laptop).** On later visits the page sends the browser key to the script, gets the phone's
   current address back, and goes to the phone's `/pair/login` with the key.
4. **Verify (phone).** The phone checks the key's hash against the list of paired browsers it fetched from the
   script (cached, refreshed while online), then sets the same HttpOnly + SameSite=Strict cookie as today.
5. **Unpair.** Either side can remove a browser. The script marks it `unpaired`; the phone drops its hash.

The existing token link, QR code and passcode stay as a backup path. The passcode becomes an optional extra lock.

## Sheet layout (two tabs)

**Phones**

| Column | Notes |
| --- | --- |
| deviceId | random id made by the app |
| name | phone name shown in the browser |
| address | current private IP |
| port | server port |
| lastSeen | updated whenever the app registers |
| deviceKeyHash | hash of the key the phone uses to talk to the script |
| pinHash | hash of the current PIN, cleared after use |
| pinExpires | when the PIN stops working |

**Browsers**

| Column | Notes |
| --- | --- |
| keyHash | hash of the browser key, never the key itself |
| deviceId | which phone it is paired to |
| label | for example "work laptop" |
| pairedAt | when it was paired |
| lastUsed | updated on each connect |
| status | `active` or `unpaired` |

## Script actions

`register` (phone), `newPin` (phone), `pair` (browser, PIN), `lookup` (browser key), `listBrowsers` (phone),
`unpair` (either). Every call is a POST. The phone uses its device key; the browser uses its browser key.
Wrong PINs are rate limited per device.

## Security notes

- PINs and keys are stored hashed, so opening the Sheet does not let anyone reuse them.
- The script address and shared secret are never committed. The app gets them from repository secrets at build
  time, as the Drive backup does today.
- The local address is a private IP and is low value by itself. The phone still checks the browser key and
  only private-network clients can connect.
- The laptop page is on GitHub Pages (`landing/pair.html`) and only talks to the Apps Script over https. It
  never calls the phone itself: "Open my phone" is a normal link, and a top-level navigation to a local http
  address is allowed. The key travels in the URL fragment, which is never sent over the network. The page
  checks that the phone address is a private IPv4 address before it builds that link.
- The script serves no page. Its laptop actions (`pair`, `lookup`, `unpair`) need no shared secret because the
  PIN or the browser key is the credential; the phone actions still need the secret.

## Open questions

1. **Where does the laptop pairing page live?** Decided: on GitHub Pages, with Apps Script as the back end only.
2. **Reuse the existing backup script or a new one?** One script with new actions is simpler, but a separate
   deployment keeps backup and pairing apart.
3. **Restyle scope.** Match the Android app's theme to the web dashboard (colors, radii, cards, dark mode).

## Build phases

1. Apps Script and Sheet, with a local mock for tests.
2. Phone: device id, Activate screen, PIN, paired browsers list, `/pair/login` endpoint, tests.
3. Laptop pairing page.
4. Restyle the Android app to match the dashboard.
