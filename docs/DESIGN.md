# Design

## 1. Requirements

| Requirement | Solution |
| --- | --- |
| `/register` and `/login` on the server | server commands; they work for players without any mod |
| Automatically generated password | 24 random letters and digits (139 bits) without easily confused characters, separate for every server and name |
| Login without asking | the server sends a hello, the client answers with the saved password |
| Security in offline mode | hash on the server, encrypted password on the network, packets blocked before login |
| Viewing and changing a password | the mod's Config screen in the mod list; a change needs the old password and a logged-in player |
| Unlocking by an operator | `/seamlessauth unlock <name>` deletes the hash |
| Works without the modpack | no dependencies other than Forge 47 |

## 2. Login flow

1. **Minecraft's login phase** (`PlayerNegotiationEvent`), before the player appears in the world. The server checks the name, refuses a second connection under the name of a logged-in player, closes an earlier connection under this name that has not logged in, waits until its character is gone, and inserts the packet gate into the connection.
2. **Joining the world** (`PlayerLoggedInEvent`). A client with the mod receives the server key, an ephemeral key and a random value. A client without the mod receives a hint in the chat.
3. **The client** compares the server's key and address with the remembered ones. If they match, it sends the encrypted password. A new password is written to disk before it is sent, so that a game crash cannot lose the only copy.
4. **The server** computes the hash on a separate thread, so the game does not stutter, and sends back an encrypted result.
5. **After success** the character moves from the world spawn, where everyone waits, to the place where the player left the game. The gate opens, held packets of other mods reach the game, and the client receives the inventory. Only now do other players receive the character, the player list entry and the "joined the game" message.

**With `forceSeamlessLogin`** the same handshake runs entirely in step 1, over the login phase's own questions and answers (`LoginExchange`). The player object is created only after the password is confirmed, so steps 2–5 and everything that holds a player are not needed. The client's answer to the last question lets the player in, after it has saved a new password.

**Changing the password** uses the same encrypted request, with both the current and the new password. The server checks the current one again, because the connection itself is not encrypted after login. The client saves the new password as pending before sending it. If the game closes before the answer arrives, the next login tries the old password and then the pending one.

## 3. Cryptography

The mod uses only algorithms built into Java 17. Only HKDF is our own, checked against a test vector from RFC 5869.

- **Hash:** PBKDF2-HMAC-SHA512, 210,000 iterations, 16 bytes of random salt. The iteration count is stored in the hash, so it can be raised later.
- **Password encryption on the network:** X25519 with the server's long-term and ephemeral keys → HKDF-SHA256 → AES-256-GCM.
  - Long-term key: only the real server can read the password and confirm the result.
  - Ephemeral key: stealing the server key later does not decrypt recorded logins.
  - The name and all exchanged values are part of the key, so a packet cannot be used on another connection or for another name.
  - Every request has a fixed length, so it does not reveal the length of the password.
- **Server identity:** the client remembers the key on the first connection, like SSH. A changed key, or a known key at a new address, holds back automatic login. The latter blocks an attack in which a foreign server relays the connection to the real one.

## 4. Threats and protections

| Attack | Protection |
| --- | --- |
| Joining under someone else's name | without the password the player stands still; only packets from a short list get through |
| Inventory clicks or other mods' packets | the gate blocks everything not on the list, including packets of unknown mods |
| Finding a base by joining under its owner's name | the character waits at the world spawn until login, and is not saved there |
| Impersonating a player just by standing there, or using the character as bait for mobs | other players do not see the character, and mobs do not target it |
| Kicking a logged-in player by joining under their name | the second connection is refused before it enters the world |
| Reading private messages under someone else's name | player chat and the inventory are sent only after login |
| Crashing the server by joining twice under one name (a Minecraft 1.20.1 bug) | the new connection waits in the login phase until the previous character has left the world |
| `steve` instead of `Steve` | names are case-insensitive |
| Password guessing | limits per connection and per IP address |
| Overload through hashing | two threads and a bounded queue |
| Theft of `accounts.json` | it contains only salted hashes |
| Eavesdropping, packet replay, impersonated server | encryption and key pinning (only with the client mod) |

For what the mod does not solve, see the [operator guide](OPERATOR.md#what-the-mod-does-not-protect-against).

## 5. Code

| File | Responsible for |
| --- | --- |
| `core/PasswordHasher`, `Handshake`, `Hkdf`, `X25519`, `ServerIdentity` | cryptography |
| `core/AccountStore`, `CredentialStore`, `SecureFiles` | storing accounts and passwords |
| `core/NameClaims`, `AttemptLimiter`, `Passwords` | name ownership, limits, password rules |
| `net/Network` | three packets: hello, request, reply |
| `server/PacketGate` | blocking packets before login |
| `server/ServerAuth`, `AuthSession`, `AuthCommands` | login flow and commands |
| `server/SavedPlace` | waiting at the world spawn and returning from it |
| `net/LoginExchange` | the handshake in the login phase, for `forceSeamlessLogin` |
| `mixin/ServerPlayerMixin`, `PlayerListMixin` | hiding players who have not logged in |
| `client/ClientAuth` | automatic login and client commands |
| `client/PasswordsScreen`, `ChangePasswordScreen` | viewing, copying and changing saved passwords |

The `core` package does not use Minecraft, so it can be tested without running the game.

## 6. In-game tests

Checked on 2026-12-28 on a Forge 47.4.13 server without other mods: steps 1–3 and 5–7, plus a relayed connection, a changed server key, damaged files, attempt limits, `requireClientMod`, a server without the mod, and single-player. The server used the finished `.jar`; the client ran in the development environment (`runClient`). **Not checked yet:** steps 4 and 8, that is, working with the TerraFirmaGreg-Modern modpack.

After larger changes, go through everything in order. Do steps 1–3 on plain Forge before moving on to the modpack.

1. `gradlew build` finishes without errors and the 26 tests pass (one is skipped on Windows).
2. `gradlew runServer`: the first time, accept the EULA in `run/server/eula.txt`, set `online-mode=false` in `run/server/server.properties` and start it again. The log shows `Seamless Auth: 0 accounts`.
3. `gradlew runClient`, join `localhost`:
   - [ ] the first join creates the account and the second logs in, both without a message or a question;
   - [ ] `accounts.json` contains a hash, not the password;
   - [ ] Mods → Seamless Auth → Config shows, hides and copies the password;
   - [ ] after changing the password there, the next join logs in automatically, and the old password no longer works.
4. Copy the `.jar` from `build/libs` to `mods/` of the TerraFirmaGreg-Modern server and client. Repeat step 3.
5. A modpack client **without** the mod:
   - [ ] can join and receives a hint in the chat;
   - [ ] cannot walk, dig, chat or touch the inventory before login;
   - [ ] before login is not visible to others, in the world or in the player list, and mobs ignore the character;
   - [ ] waits at the world spawn, and returns to the old place after login, also in the Nether, in a boat and after dying;
   - [ ] `/register` works, and so does `/login` after rejoining;
   - [ ] five wrong passwords disconnect the player.
6. Two clients at the same time:
   - [ ] joining from another computer under the name of a logged-in player is refused, and the player stays on the server.
7. Operator:
   - [ ] `/seamlessauth unlock <name>` disconnects the player, and the next join sets a new password;
   - [ ] a player without permission cannot use this command.
8. Compatibility with the modpack's mods, after login:
   - [ ] Simple Voice Chat connects;
   - [ ] the map, FTB quests and AE2 terminals work;
   - [ ] the logs contain no errors from Krypton Reno and Packet Fixer, since these mods also change networking.

9. With `forceSeamlessLogin = true`:
   - [ ] a client with the saved password joins at once, in the old place;
   - [ ] a client without it, and a client without the mod, are refused and never appear in the world;
   - [ ] neither of them disconnects the owner who is playing;
   - [ ] changing the password still works.

If something fails, `logs/latest.log` from both the server and the client is needed.

## 7. Possible further development

- `/changepassword` for players without the mod and `/authclient forget` for removing a single saved password.
- Hiding the place of the last death before login. The game sends it on joining the world, and a modified client could read it.
