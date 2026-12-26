# server: the relay and server tables

A small program for your always-on box (Unraid or anything with Docker or Java). It lets
friends join a table with a six-character **join code** instead of an address, and it
means the *host* never has to forward a port: only this server does.

It has no dependencies, keeps nothing on disk, and uses very little memory (capped at
256 MB; it needs far less).

## From GitHub, updating itself (recommended)

Every push to the `main` branch on GitHub builds one image and publishes it on GitHub's
container registry: `ghcr.io/<you>/mulligan-server`. It holds both the relay and the rules
engine for server tables. The server runs that image, and a small updater container
replaces it with the newest build once a day at 05:00. Nothing is built on the server.

There are two ways to run it. Both use the same image and the same `.env` file.

| File | Containers | When |
|------|------------|------|
| `docker-compose.ghcr.yml` | **one**: relay and all tables together | the simple choice |
| `docker-compose.ghcr-split.yml` | **two**: the relay, and one container for all tables | the relay (the only part the internet reaches) is kept apart from the rules engine, read-only and tiny |

Set-up:

1. On the server make a folder, for example `/mnt/user/appdata/mulligan`, and put the
   compose file you chose and `ghcr.env.example` from this folder in it. Rename
   `ghcr.env.example` to `.env` and set `GITHUB_OWNER` to your GitHub name in lower case.
2. **While the repository is private, the image is private too**, so the server has to sign in:
   - On GitHub: Settings → Developer settings → Personal access tokens → Tokens (classic) →
     Generate new token, with only the **read:packages** box ticked. Copy the token.
   - On the server: `docker login ghcr.io -u <your GitHub name>` and paste the token as the password.
   - On Unraid, `/root` is lost at reboot. Copy the sign-in somewhere that survives and tell
     the updater where it is (the last lines of `.env` show how).

   Once the repository is public (or you make the package public on GitHub), skip this step.
3. Start it: `docker compose -f docker-compose.ghcr.yml up -d`
   (Unraid needs the *Compose Manager* plugin for `docker compose`.)
4. Forward **TCP port 47101** on your router to the server, as below.

Good to know:

- **Tables.** `TABLES` in `.env` is how many games can run at once. Inside the container
  each table is its own process that plays one game, exits and is started again fresh.
  Allow about 2 GB of memory per table and set `MEMORY` to match.
- The updater only touches the Mulligan containers (they carry a label); nothing else on the
  server is updated by it.
- Restarting ends any game on a server table, which is why updates happen at 05:00.
  To update at once: `docker compose -f docker-compose.ghcr.yml pull` then `... up -d`.
- To stop updating by itself, remove the `updater` service from the file.
- Without Compose, the one-container form is a single command:
  `docker run -d --name mulligan --restart unless-stopped -p 47101:47101 -e MULLIGAN_TABLES=2 ghcr.io/<you>/mulligan-server:latest`
- What the container runs is chosen by `MULLIGAN_MODE`: `all` (default), `relay`, or `tables`
  (with `MULLIGAN_RELAY` naming the relay). See `entrypoint.sh`.

## Build it on the server instead

## Run it on Unraid

1. Copy the **whole project folder** to the box, for example to `/mnt/user/appdata/mulligan`
   (the server-table image is built from the project's sources; `third_party` and `data`
   are not needed).
2. In a terminal, in its `server` folder: `docker compose up -d --build`
   This starts the relay and two server tables. The first build downloads the Forge
   release (about 300 MB). (Unraid needs the *Compose Manager* plugin for `docker compose`.)
   For the relay alone: `docker compose up -d --build relay`, or without Compose:
   `docker build -t mulligan-relay .` then
   `docker run -d --name mulligan-relay --restart unless-stopped -p 47101:47101 mulligan-relay`.
3. On your router, forward **TCP port 47101** to the Unraid box.
4. In the app, on Host game and Join game, put your public address (or a dynamic-DNS
   name) in **Server**. Friends type the same thing once; it is remembered.

Check it is alive: `docker logs mulligan-relay` shows `Mulligan relay listening on port 47101`,
then a line each time a table opens, is joined, or closes.

## Server tables

A server table is the rules engine running on the box with no window and no player
hosting. In the app, Host game has **Run on: This computer / Server**. With Server, the
app asks the relay for a free table; the player who asked sets it up (format, seats, AI
opponents with decks from their own computer) and starts the game. Nobody's home
connection carries the game, so a player who drops can come back and the others play on.

- Each table container plays **one game, then exits and is started again** fresh.
  A table that is free takes about 10 seconds to be ready after the previous game.
- The number of containers is the number of games that can run at once:
  `docker compose up -d --scale table=6`. Each is capped at 2 GB of memory and 2 CPUs.
- Tables reach the relay inside Docker; they need no port of their own.
- If every table is busy, the app says so and the player can host on their own computer.
- Anyone who can reach your relay can use your server tables. There are no accounts yet.

## Try it without Docker

The app's own project, [mulligan-client](https://github.com/romealone/mulligan-client), can
run a relay from its source folder with `relay.bat` or `./relay.sh`. Then use `127.0.0.1` as
the Server on that computer, or its network address from others.

## Settings (environment variables)

| Name | Default | Meaning |
|------|---------|---------|
| `MULLIGAN_RELAY_PORT` | 47101 | Port to listen on (inside the container) |
| `MULLIGAN_MAX_TABLES` | 200 | Tables open at once |
| `MULLIGAN_MAX_CONNECTIONS` | 2000 | Connections open at once |

Built-in limits: 8 connections per table, a new connection must say what it wants within
10 seconds, about 512 KB per second per direction, and 20 wrong codes per minute from one
address before that address is refused for the rest of the minute.

## What you should know before exposing it

- **Game traffic is encrypted between the players' computers**, so neither the relay nor
  anyone on the path can read or alter it. Each player sees a six-digit check number in the
  lobby; if host and joiner read the same number, nobody is in between. The relay logs only
  codes and open/join/close.
- **Anyone who finds the port can open tables** on it, up to the limits above. There are
  no accounts. A join code is needed to reach a particular table.
- A code works only while the host's table is open and is never reused on purpose.
- Putting it behind a VPN (Tailscale, WireGuard) instead of a forwarded port avoids both
  points, at the cost of friends needing the VPN.

## Not built yet

Accounts or a password for the server, a WebSocket front so it can sit behind a normal
reverse proxy, and starting table containers on demand instead of keeping a fixed number.

If the relay restarts, hosts register again by themselves and get the same code back, and
players in a game reconnect through it (the host holds a dropped seat for two minutes).

## How it works

See the comment at the top of `src/main/java/dev/mulligan/server/Relay.java`. In short:
the host keeps one connection open to hold its code; for each joiner the relay asks the
host to open one more connection, then copies bytes between the two untouched.
