# Running r1-server

r1-server is what your R1 pairs with. It runs the assistant and server-side speech, fetches maps, places and
routes, keeps encrypted backups, and offers launcher and system updates. It is one container plus SearXNG for
web search.

## Requirements

- Docker with Compose. The image is built for the machine you run it on: amd64 and arm64 both work.
- A host name with HTTPS that the R1 can reach. Either put a reverse proxy in front of `127.0.0.1:8080`, or use
  a Cloudflare Tunnel (no open port at all).
- About 2 GB of disk for the speech models in the image, plus whatever the map cache and backups grow to.

## First start

```sh
cd server
cp .env.example .env && chmod 600 .env
#   R1_PUBLIC_URL=https://r1.your-domain.example   (required: devices and the web page use it)
#   SEARXNG_SECRET=$(openssl rand -hex 32)
docker compose up -d --build              # or: docker compose --profile tunnel up -d --build
curl https://r1.your-domain.example/v1/health   # {"ok":true,"protocol":"r1-v2"}
```

The build downloads its speech models (GigaAM v4 for server-side recognition, plus the Spanish pack the R1 can
fetch) and checks each by SHA-256. Python dependencies are installed exactly as pinned in `uv.lock`.

## Pairing an R1

```sh
docker compose exec r1 r1-server pair "My R1"
```

This prints a one-time code and a QR, both valid for 10 minutes. On the R1, open **Settings → Server** and point the
camera at the QR. You can also type the code as `R1P-XXXXX-XXXXX@r1.your-domain.example`.

The QR carries the server's address and the fingerprint of its key, so the R1 knows it is talking to the right
server. A typed code takes the key on trust at first use. After five wrong codes, an address has to wait 15 minutes.

## The owner's web page

Open `R1_PUBLIC_URL` in a browser. To sign in, scan the page's QR with the paired R1, check that the same number
shows on both, and press the side button. Before any R1 is paired, the page asks for a code instead:

```sh
docker compose exec r1 r1-server login
```

On the page you can see and cut off devices, pair a new one, and set up the assistant.

## The assistant

In the page's **AI** section, choose one model, or a simple one for short requests and a stronger one for harder
ones. Providers:

- **Claude** or **OpenAI**: paste an API key. It is encrypted in the browser with the server's key and stored
  encrypted in `/data/ai.json`.
- **Ollama** on the same host (`OLLAMA_URL`) or **Ollama Cloud**.

`R1_CHAT_MODEL` in `.env` is a fallback while nothing is chosen on the page.

The assistant can search the web through your SearXNG and read pages. It reads only public addresses, and only
links that came from you, the R1's screen, a QR code or search results. A page therefore cannot make it send
your messages or location to an address it built itself.

Its other tools run on the R1. Anything that sends a message, places a call or deletes something waits for a
press on the device.

Spending limits per device: `R1_AI_PER_MIN` (20) and `R1_AI_PER_DAY` (600) model requests. Past them, the R1
gets `429`.

## Command line

All commands run inside the container: `docker compose exec r1 r1-server <command>`.

| Command | What it does |
|---|---|
| `pair [name]` | one-time pairing code and QR (10 minutes) |
| `login` | one-time code for the web page (when no R1 is at hand) |
| `devices` | paired devices, expiry, last seen |
| `revoke <device_id>` | cut a device off now |
| `audit [-n 30]` | the request log, rejected requests included |
| `dump > backup.tar` | the server's key, its database and the R1 backups, as a tar on stdout |
| `release publish <apk> --code N --name X [--min-os V]` | offer a launcher build to devices |
| `release show` | the launcher release on offer |
| `os publish <dir> --version V` | offer a system payload (`payload.bin` + `payload_properties.txt`) |
| `os show` | the system release on offer |

The command line speaks `R1_LANG` (`en`, `ru`, `es`).

### Publishing a launcher update

```sh
docker compose exec -T r1 sh -c 'cat > /tmp/app.apk' < app-release.apk   # the container is read-only; /tmp is a tmpfs
docker compose exec r1 r1-server release publish /tmp/app.apk --code 13 --name 0.13.0
```

A device installs it only if all three hold:

- the SHA-256 matches the one in the signed, encrypted reply;
- the APK is signed with the same certificate as the running launcher;
- its version code is higher than the running one.

Use `--min-os` when the new launcher needs a privileged permission that only a newer image grants.

## Backups

- **R1 → server.** Once a day over Wi-Fi, the R1 uploads its data encrypted with a key derived from 12 words the
  owner wrote down. The server cannot read these backups. It keeps the last 7 daily and 5 weekly copies, up to
  `R1_BACKUP_MAX_GB`.
- **The server itself.** `r1-server dump` writes the server key, the database and the encrypted R1 backups to
  stdout. Keep that archive private, because it contains the server's private key. To restore, unpack it into a
  fresh volume before the first start:
  `docker compose run --rm -T --entrypoint tar r1 -xf - -C /data < backup.tar`.
  Paired R1s keep working. API keys in `ai.json` are not in the dump: enter them again.

Losing the volume `r1data` (and with it `server_ec.pem`) means pairing every R1 again.

## Settings

See `.env.example`. The less obvious ones:

| Variable | Default | Meaning |
|---|---|---|
| `R1_MAPS`, `R1_GEO`, `R1_ROUTES` | `on` | Map tiles (OpenFreeMap), places (Nominatim), routes (OSRM at routing.openstreetmap.de). `off` disables. |
| `R1_TILEJSON`, `R1_GEO_URL`, `R1_ROUTER_URL` | public instances | Your own tile, Nominatim or OSRM servers instead. |
| `R1_TILES_MAX_MB` | 2000 | Tile cache on disk. |
| `R1_ASR_THREADS` | 4 | CPU threads for server-side recognition. |
| `R1_KEEP_DAYS` | 90 | Audit log and telemetry retention. |

The public OpenStreetMap services have usage policies. For more than a device or two, run your own.

## Privacy notes

- The R1 encrypts every request and reply body end to end with the server's key. A TLS-terminating proxy sees
  request paths, sizes and times, not contents.
- The audit log keeps sizes, timings and tool names, never what was said.
- Telemetry (crash reports, model, battery and network type) goes to your server unless it is switched off in
  the R1's **Settings → Data**.
- Whatever the assistant sends to a cloud model leaves your server. For that model's provider, the conversation
  is as private as their terms make it.
