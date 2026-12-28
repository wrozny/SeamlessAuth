# Server operator guide

## First start

1. Turn on the whitelist (`/whitelist on`) if the server already has player characters. Until a name has a password, the first person to join and set one takes it.
2. Put the mod in `mods/`, set `online-mode=false` and start the server. The log should show `Seamless Auth: 0 accounts, server key fingerprint ...`.
3. **Register the names of all operators first.** An unprotected operator name gives a stranger full control of the server.
4. Ask the other players to join and set their passwords.

## Updating the mod

Version 1.0.0 and later versions that can change passwords use different packets. Update the server and the clients together: a player with the other version of the mod cannot join. Players without the mod are not affected. Accounts and saved passwords stay.

## Changing a password

Players with the mod change their password in **Mods → Seamless Auth → Config** while logged in. A player without the mod needs `/seamlessauth unlock` and a new registration.

## Unlocking a player

When a player has lost their password or deleted their game installation:

```
/seamlessauth unlock Name
```

In the server console, type the same without the slash. The command deletes the hash and disconnects the player if they are online. The character, inventory and progress stay.

**The name is free from that moment on:** the first person to join and set a password takes it. Arrange for the player to join right away.

If the player has the mod and a saved password, they register again with the same password. If you are unlocking the account because the password leaked, the player must delete `seamlessauth/client/credentials.json` on their computer before joining (this removes their passwords for all servers).

## Commands

They require operator level 3 or the console.

| Command | What it does |
| --- | --- |
| `/seamlessauth unlock <name>` | deletes the password hash and frees the name |
| `/seamlessauth info <name>` | shows when the name was registered |
| `/seamlessauth fingerprint` | shows the server key fingerprint, which players can compare |

## Files and backups

Both files are in `seamlessauth/server/` in the server folder, outside the world folder. **Include this folder in your backups.**

| File | Contents | If lost |
| --- | --- | --- |
| `accounts.json` | names and password hashes | all names are free |
| `identity.json` | the server's private key | players with the mod get a warning and must type `/authclient trust` |

Do not share either of them. If a file is damaged, the server deliberately does not start: starting with an empty account list would let anyone take any name. Restore a backup in that case. When moving the server, copy the whole folder. Do not edit `accounts.json` while the server is running.

## Configuration

The file is `config/seamlessauth-server.toml`. Restart the server after changing it.

| Option | Default | Meaning |
| --- | --- | --- |
| `language` | `EN` | language of server messages, `EN` or `PL` |
| `loginTimeoutSeconds` | `120` | time to log in |
| `attemptsPerConnection` | `5` | wrong passwords before disconnecting |
| `failuresPerIp` | `15` | wrong passwords from one IP in 10 minutes, `0` turns it off |
| `registrationsPerIp` | `5` | new accounts from one IP in an hour, `0` turns it off |
| `minPasswordLength` | `8` | minimum password length |
| `pbkdf2Iterations` | `210000` | cost of hashing |
| `adminPermissionLevel` | `3` | operator level required for the commands |
| `requireClientMod` | `false` | `true` admits only players with the mod |
| `forceSeamlessLogin` | `false` | `true` checks the saved password while connecting; see below |
| `sameIpTakeover` | `true` | after a lost connection, a player returns at once if they have the same IP |
| `enableInOnlineMode` | `false` | requires passwords with `online-mode=true` too |

**`forceSeamlessLogin = true`** is the strictest mode. The server checks the password before the player enters the world, so a player either joins normally or is disconnected at once:

- a name with the right saved password joins straight away, in the place where the player left the game;
- a name whose password is not saved in this Minecraft installation is refused, and never appears on the server;
- a new name gets a password automatically. To decide who may take new names, use the whitelist;
- a client without the mod is refused, and there is no `/login` or `/register`;
- a refused connection cannot disconnect the owner of the name. The owner can return at once after a lost connection, from any address.

To play from another computer, copy `seamlessauth/client/credentials.json` there, or unlock the name with `/seamlessauth unlock <name>`. If the server's key or address has changed, the game asks whether to trust it before sending the password.

**Tunnel or proxy** (such as playit.gg, ngrok, Velocity): the server then sees all players under one address. If it is the address of the same computer, the mod adjusts the limits by itself. If the tunnel runs on another machine, set `failuresPerIp = 0`, `registrationsPerIp = 0` and `sameIpTakeover = false`.

## What the mod does not protect against

- **The password of a player without the mod travels over the network in plain text**, because offline mode does not encrypt the connection. The client mod encrypts the password. `requireClientMod = true` removes this problem completely.
- **The connection is still not encrypted after login.** Someone who controls the network between the player and the server can take over an ongoing session, although they will not learn the password of a client with the mod. A VPN such as WireGuard or Tailscale gives full protection.
- **Everyone waits at the world spawn until login**, and returns to the place where they left the game right after it. Someone who joins under another player's name therefore does not learn where the character stands. They do see the surroundings of the spawn and system messages, such as who joined the server. They do not see the inventory or player chat, including private messages, and cannot do anything.
- **Anyone who copies a player's `credentials.json` can log in as that player.**
- The mod has not had an external security audit.

## Common problems

| Symptom | What to do |
| --- | --- |
| "A player with this name is already logged in" after a lost connection | wait until the server notices that the old connection is gone, or remove the player with `/kick` |
| "This name is registered as …" | the player must type the name with the same letter case |
| The client warns about a changed key | compare the fingerprint with `/seamlessauth fingerprint`; if the server was not reinstalled, do not tell the player to confirm it |
| "Too many attempts" | wait 10 minutes or restart the server |
