# Security model

What EMBER protects, how, and what it does not. Found a hole? See [SECURITY.md](../SECURITY.md).

## Parties

- **The R1** holds a P-256 key in the Android Keystore. The key never leaves the device.
- **Your server** has its own P-256 key (`/data/server_ec.pem`), the list of paired devices, and the API keys you
  gave it.
- **The path between them** may end TLS before your server, for example at Cloudflare. EMBER assumes such a proxy
  can read and change HTTP, and still keeps request contents from it.

## Pairing

`r1-server pair` makes a one-time code: about 49 bits, stored only as a hash, valid for 10 minutes. The QR also
carries the server's address and the fingerprint of the server's key.

The R1 sends its public key along with the code. The server answers with the device ID and its own public key,
and the R1 checks that key against the fingerprint from the QR. A code typed by hand has no fingerprint, so that
first contact is trust-on-first-use.

Guessing a code is not practical:

- after 5 wrong codes, an address waits 15 minutes;
- after 50 wrong codes from all addresses together, every open code is dropped.

A device key stays valid for 30 days after its last use. `r1-server revoke` cuts it off at once.

## Requests (protocol r1-v2)

Every request carries a device ID, a time, a nonce and a one-time P-256 key. It is signed with ECDSA-SHA256 by
the Keystore key over:

```
r1-v2\n<METHOD>\n<path with query>\n<unix time>\n<nonce>\n<one-time key>\n<sha256 of the body>
```

The server accepts a request only if all of these hold:

- the device is paired, not revoked and not expired;
- the time is within 60 seconds of the server's;
- the nonce has not been seen before;
- the signature verifies.

Bodies are encrypted in both directions:

```
shared = ECDH(one-time key, server key)
k_req, k_resp = HKDF-SHA256(shared, salt = nonce, info = "r1-v2 " + device_id)
body = AES-256-GCM, with method and path as associated data
```

A TLS-terminating proxy therefore sees paths, sizes and times, but no contents. It cannot forge or replay a
request. It also cannot hand the R1 a different server key after a QR pairing.

Code: `server/r1server/auth.py`, `crypto.py`, `launcher/…/net/R1Protocol.kt`, `R1Crypto.kt`. The launcher
checks itself against a fixed test vector the server also produces (`R1CryptoTest`).

## The owner's web page

The page is served over ordinary TLS, without the r1-v2 encryption.

- **Sign-in.** Scan the page's QR with a paired R1, compare the number shown on both, and press the side
  button. Alternatively, use a one-time code from `r1-server login`.
- **Session.** A random token is stored on the server as a hash. The cookie is `__Host-`, `HttpOnly`, `Secure`
  and `SameSite=Strict`. A session ends after 12 hours without use, or after a week in any case.
- **Request checks.** Every call must carry a custom header, which a cross-site form cannot send. The Origin
  must match the page.
- **Content Security Policy** is strict, and the page inserts no HTML from data.
- **API keys** are encrypted in the browser with the server's public key before they are sent. They are stored
  encrypted.

## Outbound requests the server makes for the R1

Pages for the assistant and podcast feeds come from addresses a device or a model chooses, so the server
guards them:

- only `http(s)`;
- every address the name resolves to must be public;
- the connection goes to the exact address that was checked, with the name kept for TLS (no DNS rebinding);
- every redirect is checked again;
- size and time are capped;
- feeds with a DTD are refused.

**Prompt injection.** The assistant may open only links that came from you, from what is on the R1's screen,
from a QR code, or from search results, matched exactly. Links inside fetched pages or SMS don't count, because
others write those. So a page that tells the model to read your SMS and "open https://evil.example/?d=…" fails.
So does a page that lists one link per digit.

**Cost.** Each device has a per-minute and per-day budget of model requests. Body sizes are capped while they are
read, including chunked uploads.

## Updates

- **Launcher.** The server's signed, encrypted reply names the SHA-256 of the APK. The APK must also be signed
  by the same certificate as the running launcher (compared by SHA-256), and its version code must be higher.
- **System.** The payload's SHA-256 is checked, and the launcher refuses a version that is not newer than the
  running one. `update_engine` verifies the signature against the certificate in the image's `otacerts.zip`:
  your key, not Rabbit's and not an AOSP test key.

## Backups

The R1 encrypts its backups with a key derived from 12 words the owner writes down. The server stores what it
cannot read.

## Known limits

- **USB debugging stays on.** The R1 has no Settings app, so the launcher keeps adb enabled. Only the computer
  whose key was built into the image may connect (`ro.adb.secure=1`). Anyone holding that computer, or the
  unlocked device itself in fastboot, controls the R1.
- **An unlocked bootloader** means physical access is full access. That is the cost of running your own system.
- **Web sign-in can be phished.** An attacker can show you *their* sign-in QR and ask you to approve it on your
  R1. Approve only a sign-in you started yourself, in a browser you are looking at. Any paired R1 can approve a
  sign-in.
- **A paired R1 is trusted.** Someone who extracts or uses a paired device can spend your AI budget up to the
  limits, and can read what the server would give that device. Revoke lost devices.
- **The home screen accepts a few intents from other apps** (an alarm id, the focus timer). The image ships no
  third-party apps; installing some changes that.
- **The caller's address comes from a header** (`R1_CLIENT_IP_HEADER`, `CF-Connecting-IP` by default) for
  per-address limits. Set it to a header your proxy overwrites, or leave it empty to use the TCP peer. Otherwise a
  client can forge it to dodge the per-address lockout. The global backstop still applies.
- **The web page itself comes through your proxy.** A proxy that can rewrite pages could change the script that
  encrypts your API keys. Device traffic is not affected.
