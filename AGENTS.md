# AGENTS.md

Guidance for people and agents developing this project. The user-facing description is in the [README](README.md).

## What the project is

A Forge 1.20.1 mod (Java 17) that adds password login to `online-mode=false` servers. One `.jar` for server and client:

- it is **required on the server** and optional on the client;
- a client with the mod registers and logs in by itself, with an encrypted password;
- a client without the mod uses `/register <password> <password>` and `/login <password>`;
- an operator frees a name with `/seamlessauth unlock <name>`.

The target modpack is TerraFirmaGreg-Modern 0.13.21 (Forge 47.4.13), but the mod must work on any Forge 47 and must not require other mods.

## Commands

`gradlew.bat` on Windows, `./gradlew` on Linux and macOS.

| Command | What it does |
| --- | --- |
| `gradlew build` | compiles, runs the tests and puts the finished mod in `build/libs/` |
| `gradlew test` | `core` tests only |
| `gradlew runServer` | development server in `run/server` |
| `gradlew runClient` | development client in `run/client` |

Only the file from `build/libs/` is meant for the game. The one in `build/devlibs/` does not work outside the development environment.
CI (`.github/workflows/build.yml`) runs `gradlew build` on every push and saves the `.jar` as the `seamlessauth` artifact.

## Code layout

Everything is in `src/main/java/seamlessauth/`.

| Location | Responsible for |
| --- | --- |
| `core/` | cryptography, file storage, name ownership, limits and password rules |
| `net/LoginExchange` | the same handshake in the login phase, for `forceSeamlessLogin` |
| `net/Network` | the `seamlessauth:main` channel and three packets: hello, request, reply |
| `server/ServerAuth` | server lifecycle and the login flow, from `PlayerNegotiationEvent` to opening the gate |
| `server/PacketGate` | Netty handler that lets only listed packets through before login |
| `server/AuthSession` | state of one connection, kept in a Netty channel attribute |
| `server/AuthCommands`, `Messages`, `ServerConfig` | commands, server texts, configuration |
| `mixin/` | hiding players who have not logged in, where Forge has no event |
| `client/ClientAuth` | automatic login and client commands |
| `client/PasswordsScreen`, `ChangePasswordScreen` | viewing, copying and changing saved passwords |

`core/` must not import Minecraft or Forge, so that the JUnit tests run without the game. Put any logic that can be separated from the game there.

## Security rules

A change that breaks any of these is a bug, even if everything works.

1. **The gate blocks by default.** Add a packet type to `ALWAYS_ALLOWED` only if the player cannot stay connected or log in without it, and the packet does not affect the world. Cancelling Forge events is not enough: inventory clicks and other mods' packets do not fire any.
2. **Other mods' packets are held, not lost**, and reach the game after login. Otherwise Simple Voice Chat, for example, would not connect until the player rejoins. Buffers of held packets must be released.
3. **A damaged file stops everything.** The server does not start with an unreadable `accounts.json` or `identity.json`, and the client does not overwrite an unreadable `credentials.json`. An empty account list would let anyone take any name.
4. **Passwords never go to logs or chat.** `/authclient password` only copies the password to the clipboard, and `PasswordsScreen` shows it only after a click.
5. **The client saves a new password to disk before sending it** (`savePending`) and confirms it after the server replies (`confirm`). During a change the old password stays until then.
6. **The client sends a password only to a trusted server.** A password belongs to a server key, not an address. `NEW_ADDRESS` and `KEY_CHANGED` hold back the login until `/authclient trust`.
7. **A second connection to a name in use is refused in the login phase**, before the game kicks the logged-in player. `NameClaims` takes care of this.
8. **Two players with the same name must never exist in the world**, not even for one tick, because Minecraft 1.20.1 then crashes: both share one advancement tracker. That is why `ServerAuth.replaceEarlier` holds the new connection in the login phase until the previous player is gone.
9. **Do not send the name owner's data before login**: neither the inventory nor player chat (`PacketGate.isPrivate`).
10. **Players who have not logged in are invisible.** Others get neither the character, the player list entry, nor the join and leave messages, mobs do not target them, and the character does not collide with anything. `ServerAuth.reveal` sends all of it after login; the list entry has to go before the character.
11. **The owner's place stays secret until login.** `SavedPlace` keeps the character at the world spawn until then. Players who have not logged in must never be saved, or the file would lose the real place.
12. **With `forceSeamlessLogin`, nothing happens to the name before the password is confirmed.** Until then the connection does not enter `NameClaims`, so it cannot disconnect the owner, and there is no player object. Only `ServerAuth.admit` lets anyone in.
13. **Compare names through `AccountStore.key`.** `steve` must not be able to pose as `Steve`.
14. **Write files with secrets through `SecureFiles.writePrivate`**: it is atomic and gives access only to the owner.
15. **Only algorithms built into Java 17.** Only HKDF is our own, checked against a test vector from RFC 5869.

## Threads

- `AuthSession` fields belong to the server thread unless they are `volatile`.
- `PacketGate` fields (`held`, `hotbarSlot`) belong to the channel's network thread. From outside, use `ctx.executor()`.
- Two worker threads with a queue of 64 tasks compute hashes. Do not run PBKDF2 on the server thread. The result comes back through `server.execute`.
- `AccountStore`, `CredentialStore`, `NameClaims` and `AttemptLimiter` are synchronized.

## What to watch out for

- **Protocol:** `AuthStatus` is sent as `ordinal()`, so add new values at the end. Any change to the packets, `AuthStatus` or `Handshake` requires raising `Network.PROTOCOL`, and a change to key derivation also requires a new `seamlessauth-v1` label.
- **File formats** have a `version` field that the code does not check yet. When you change a format, add reading of the old one.
- **Server texts** are in the `Messages` enum in two languages (EN by default, and PL), because a player without the mod has no language files. **Client texts** are in `assets/seamlessauth/lang/`. `pl_pl.json` and `en_us.json` must have the same keys.
- **The configuration** `config/seamlessauth-server.toml` is of type `COMMON` despite its name. Describe every new option in `docs/OPERATOR.md` too.
- **Client classes** must not load on a dedicated server. Call `ClientAuth` only through `DistExecutor`, as `Network` does.
- **A client without the mod must be able to join.** That is why the channel uses `acceptMissingOr` and `mods.toml` has `displayTest="IGNORE_ALL_VERSION"`.
- **`/login` and `/register`** exist on both sides. The client takes them over only on servers with the mod, to encrypt the password. The odd argument name `password> <password` is intentional: the game shows it as `<password> <password>`.
- **Local addresses** (tunnel, proxy) are not subject to per-IP limits or `sameIpTakeover`; wrong passwords are then counted per name.
- The mod deliberately does nothing in single-player and LAN games, or with `online-mode=true` unless `enableInOnlineMode` is on.

## Tests

- A change in `core/` needs a test in `src/test/java/seamlessauth/core/`.
- JUnit tests do not cover `net/`, `server/` and `client/`. Check changes there in the game using the [test list](docs/DESIGN.md#6-in-game-tests), separately with and without the client mod.
- After changing the login phase, repeatedly open two connections at once under the same new name. The server must survive. Without `replaceEarlier` it crashed on the second attempt.
- On Windows one test (`secretFilesArePrivate`) is skipped, because it checks POSIX file permissions.

## Style

- **All repository content visible to users must be in English:** README, `docs/`, mod texts, release notes, commits and pull requests. So must code, names and comments.
- The exception is translations provided next to the English text, such as `pl_pl.json` and the Polish texts in `Messages`. English is always the default.
- Comments explain the reason instead of repeating the code.
- `final` classes, data in records, no dependencies besides Forge.

## Releasing

1. Raise `mod_version` in `gradle.properties` and update the `.jar` file name in the README and `docs/CURSEFORGE.md`.
2. Run the in-game tests.
3. Continue with [docs/CURSEFORGE.md](docs/CURSEFORGE.md).

The license is MIT. It must be the same in `LICENSE`, `mods.toml` and on the CurseForge page.

## Known limitations and ideas

- The password of a player without the mod travels over the network in plain text, and the connection stays unencrypted after login.
- The packets sent on joining the world include the place of the owner's last death. A modified client could read it before login.
- Planned: `/changepassword` for players without the mod, `/authclient forget` for removing a single saved password.

## Documentation

- [docs/DESIGN.md](docs/DESIGN.md): requirements, cryptography, threat model, test list
- [docs/OPERATOR.md](docs/OPERATOR.md): installation, configuration, backups, common problems
- [docs/CURSEFORGE.md](docs/CURSEFORGE.md): publishing

A change in behavior requires updating the relevant document in the same commit.
