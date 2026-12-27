// Pairing landing page. The laptop's pairing page sends the browser here with its key in the URL fragment
// (#k=...). A fragment never goes over the network and is not logged by the phone; this script trades the key
// for the normal session cookie and then opens the dashboard.
(function () {
  var title = document.getElementById('title');
  var msg = document.getElementById('msg');

  function fail(heading, text) {
    title.textContent = heading;
    msg.textContent = text;
  }

  var match = /(?:^#|&)k=([A-Za-z0-9_-]{16,200})/.exec(location.hash);
  // Remove the key from the address bar and history right away.
  history.replaceState(null, '', location.pathname);
  if (!match) {
    fail('This page needs a pairing key', 'Open it from your Phone Link pairing page.');
    return;
  }

  function post(path) {
    return fetch(path, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ key: match[1] }),
      credentials: 'same-origin',
      cache: 'no-store',
    });
  }

  // First the session cookie, then the unlock cookie, so a paired browser skips the passcode screen.
  post('/pair/login')
    .then(function (res) { return res.ok ? post('/pair/unlock') : res; })
    .then(function (res) {
      if (res.ok) {
        location.replace('/');
        return;
      }
      if (res.status === 429) {
        fail('Too many tries', 'Wait a minute, then open the pairing page again.');
      } else if (res.status === 404) {
        fail('Pairing is off on this phone', 'Open the app and tap Activate pairing.');
      } else {
        fail('This browser is not paired', 'Pair it again from the Phone Link pairing page.');
      }
    })
    .catch(function () {
      fail('Could not reach the phone', 'Check that the app is running and you are on the same network.');
    });
})();
