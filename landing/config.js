// The ONLY file you need to edit to point the landing page at your APK.
//
// The Pages workflow (.github/workflows/pages.yml) regenerates this file on every deploy from the
// latest GitHub Release, so normally you never touch it. Edit it by hand only to host the APK elsewhere.
export const CONFIG = {
  // Stable "latest release" URL: GitHub always redirects it to the newest gallery.apk asset.
  downloadUrl: 'https://github.com/OWNER/REPO/releases/latest/download/gallery.apk',
  // Shown next to the button. Leave empty to hide.
  version: '',
  size: '',
  // The pairing back end (an Apps Script web app address). The Pages workflow fills it from the
  // GALLERY_PAIRING_URL repository secret.
  pairingUrl: '',
};
