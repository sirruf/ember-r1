# r1-server

The server an EMBER R1 pairs with: signed and encrypted API, the assistant, speech, maps, updates and the owner's
web page. Python 3.12, FastAPI, SQLite in a Docker volume.

```sh
cp .env.example .env && chmod 600 .env    # set R1_PUBLIC_URL and SEARXNG_SECRET
docker compose up -d --build
docker compose exec r1 r1-server pair     # a one-time code and a QR for the R1, valid 10 minutes
```

Everything else — HTTPS in front, the assistant, limits, backups, updates, the command line — is in
[../docs/server.md](../docs/server.md). The protocol is described in [../docs/security-model.md](../docs/security-model.md).

## Tests

```sh
uv venv .venv && uv pip install -p .venv/bin/python -e '.[test]' && .venv/bin/python -m pytest -q
```
