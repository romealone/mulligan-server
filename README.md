# Mulligan server

The hosting side of [Mulligan](https://github.com/romealone/mulligan-client): what you run on
an always-on machine so that friends can play online together. **Players do not need this.**
The app plays solo by itself and connects to a server only when given one.

One container image holds both parts:

- **the relay**: friends join a table by a six-character code, and nobody at home has to
  forward a port; only this server does (TCP 47101);
- **server tables**: the game itself runs on the server instead of on a player's computer.

## Run it

`ghcr.io/romealone/mulligan-server` is built by GitHub on every push to `main`. Two layouts,
same image:

| File | Containers |
|------|------------|
| `server/docker-compose.ghcr.yml` | one: the relay and all tables together |
| `server/docker-compose.ghcr-split.yml` | two: the relay, and one container for all tables |

Both include an updater that swaps in the newest image once a day at 05:00. Step-by-step
set-up, for Unraid or anything with Docker, is in [server/README.md](server/README.md).

The shortest form, with no Compose:

    docker run -d --name mulligan --restart unless-stopped -p 47101:47101 -e MULLIGAN_TABLES=2 ghcr.io/romealone/mulligan-server:latest

## What is in here

| Path | What it is |
|------|------------|
| `server/` | The image recipe (`Dockerfile.table`), the start script (`entrypoint.sh`), the Compose files and the set-up guide |
| `server/src` | The relay |
| `protocol/`, `deckio/`, `engine-api/`, `host/`, `engine-forge/` | Code shared with the app. **It is edited in mulligan-client and copied here** with that project's `tools/sync-server.sh`; `SHARED-CODE-VERSION.txt` says which client commit the copy is from. Server and app must be built from the same version of it to talk to each other |

The image build downloads the [Forge](https://github.com/Card-Forge/forge) rules engine
(about 310 MB) and keeps only the parts a server uses.

## Licence

GPL-3.0-or-later, because the server links the Forge rules engine and includes patched
copies of a few of its files. See `LICENSE` and `NOTICE.md`.

## Disclaimer

Mulligan is unofficial Fan Content permitted under the Fan Content Policy. Not
approved/endorsed by Wizards. Portions of the materials used are property of Wizards of
the Coast. ©Wizards of the Coast LLC.
