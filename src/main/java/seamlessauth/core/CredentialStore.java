package seamlessauth.core;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.Set;

/**
 * The client's passwords, stored per server key and player name, and the addresses each key was seen at.
 *
 * <p>Passwords belong to a server key, not an address. A different server therefore never receives them,
 * and a server that merely repeats someone else's public key cannot decrypt what it gets.
 */
public final class CredentialStore {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    public enum Trust {
        /** Neither the address nor the key was seen before. */
        FIRST_USE,
        /** The key is the one this address used before. */
        TRUSTED,
        /** A known server at a new address: it moved, or someone is relaying the connection. */
        NEW_ADDRESS,
        /** This address used to have another key: it was reinstalled, or someone is impersonating it. */
        KEY_CHANGED
    }

    /** One saved password, for display. The player name is in lower case. */
    public record Saved(String serverId, List<String> addresses, String playerName, String password) {
        public boolean belongsTo(byte[] serverKey, String name) {
            return serverId.equals(id(serverKey)) && playerName.equals(AccountStore.key(name));
        }

        /** Keeps the password out of logs. */
        @Override
        public String toString() {
            return "Saved[" + playerName + " at " + addresses + "]";
        }
    }

    private final Path file;
    private final FileFormat data;

    private CredentialStore(Path file, FileFormat data) {
        this.file = file;
        this.data = data;
    }

    public static CredentialStore load(Path file) throws IOException {
        if (!Files.exists(file)) {
            return new CredentialStore(file, new FileFormat());
        }
        try {
            FileFormat data = GSON.fromJson(Files.readString(file), FileFormat.class);
            for (StoredServer server : data.servers.values()) {
                if (server.addresses == null || server.accounts == null) {
                    throw new IllegalArgumentException("Incomplete server entry");
                }
            }
            return new CredentialStore(file, data);
        } catch (RuntimeException e) {
            throw new IOException("Cannot read saved passwords from " + file, e);
        }
    }

    public synchronized Trust check(String address, byte[] serverKey) {
        StoredServer known = data.servers.get(id(serverKey));
        if (known != null && known.addresses.contains(address)) {
            return Trust.TRUSTED;
        }
        if (data.servers.values().stream().anyMatch(server -> server.addresses.contains(address))) {
            return Trust.KEY_CHANGED;
        }
        return known != null && !known.addresses.isEmpty() ? Trust.NEW_ADDRESS : Trust.FIRST_USE;
    }

    /** Ties the address to this key, replacing any earlier key for the address. */
    public synchronized void trust(String address, byte[] serverKey) throws IOException {
        data.servers.values().forEach(server -> server.addresses.remove(address));
        server(serverKey).addresses.add(address);
        save();
    }

    /** The confirmed password or, if the game closed before the server answered, the one that was being registered. */
    public synchronized Optional<String> password(byte[] serverKey, String playerName) {
        StoredServer server = data.servers.get(id(serverKey));
        StoredAccount account = server == null ? null : server.accounts.get(AccountStore.key(playerName));
        if (account == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(account.password != null ? account.password : account.pending);
    }

    /** A new password whose change the server never confirmed. It may or may not have replaced the old one. */
    public synchronized Optional<String> pending(byte[] serverKey, String playerName) {
        StoredServer server = data.servers.get(id(serverKey));
        StoredAccount account = server == null ? null : server.accounts.get(AccountStore.key(playerName));
        return account == null ? Optional.empty() : Optional.ofNullable(account.pending);
    }

    public synchronized List<Saved> all() {
        List<Saved> all = new ArrayList<>();
        data.servers.forEach((id, server) -> server.accounts.forEach((name, account) -> {
            String password = account.password != null ? account.password : account.pending;
            if (password != null) {
                all.add(new Saved(id, List.copyOf(server.addresses), name, password));
            }
        }));
        return all;
    }

    /** Must be called before a registration or change is sent, so that a crash cannot lose the only copy. */
    public synchronized void savePending(byte[] serverKey, String playerName, String password) throws IOException {
        account(serverKey, playerName).pending = password;
        save();
    }

    public synchronized void confirm(byte[] serverKey, String playerName, String password) throws IOException {
        StoredAccount account = account(serverKey, playerName);
        if (password.equals(account.password) && account.pending == null) {
            return;
        }
        account.password = password;
        account.pending = null;
        save();
    }

    private StoredServer server(byte[] serverKey) {
        return data.servers.computeIfAbsent(id(serverKey), k -> new StoredServer());
    }

    private StoredAccount account(byte[] serverKey, String playerName) {
        return server(serverKey).accounts.computeIfAbsent(AccountStore.key(playerName), k -> new StoredAccount());
    }

    private void save() throws IOException {
        SecureFiles.writePrivate(file, GSON.toJson(data));
    }

    private static String id(byte[] serverKey) {
        return Base64.getEncoder().encodeToString(serverKey);
    }

    private static final class FileFormat {
        String warning = "These are your server passwords. Do not share this file.";
        int version = 1;
        Map<String, StoredServer> servers = new TreeMap<>();
    }

    private static final class StoredServer {
        Set<String> addresses = new TreeSet<>();
        Map<String, StoredAccount> accounts = new TreeMap<>();
    }

    private static final class StoredAccount {
        String password;
        String pending;
    }
}
