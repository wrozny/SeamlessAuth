package seamlessauth.core;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

/** The server's name-to-hash table. Names are case-insensitive, so "steve" cannot pose as "Steve". */
public final class AccountStore {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    public record Account(String name, String hash, String registeredAt) {}

    private final Path file;
    private final Map<String, Account> accounts = new TreeMap<>();

    private AccountStore(Path file) {
        this.file = file;
    }

    /**
     * A damaged file is an error. Starting with an empty table instead would let anyone claim any name.
     */
    public static AccountStore load(Path file) throws IOException {
        AccountStore store = new AccountStore(file);
        if (!Files.exists(file)) {
            return store;
        }
        try {
            FileFormat data = GSON.fromJson(Files.readString(file), FileFormat.class);
            for (StoredAccount stored : data.accounts) {
                PasswordHasher.validate(stored.passwordHash);
                Account account = new Account(stored.name, stored.passwordHash, stored.registeredAt);
                if (store.accounts.put(key(stored.name), account) != null) {
                    throw new IllegalArgumentException("Duplicate account " + stored.name);
                }
            }
            return store;
        } catch (RuntimeException e) {
            throw new IOException("Cannot read account file " + file + "; repair it or restore a backup", e);
        }
    }

    public synchronized Optional<Account> find(String name) {
        return Optional.ofNullable(accounts.get(key(name)));
    }

    public synchronized List<String> names() {
        return accounts.values().stream().map(Account::name).toList();
    }

    /** Returns false if someone registered the name first. */
    public synchronized boolean register(String name, String hash) throws IOException {
        if (accounts.containsKey(key(name))) {
            return false;
        }
        put(new Account(name, hash, Instant.now().truncatedTo(ChronoUnit.SECONDS).toString()));
        return true;
    }

    /** Swaps in a new hash. Returns false if the account changed or was unlocked in the meantime. */
    public synchronized boolean replaceHash(Account expected, String newHash) throws IOException {
        if (!expected.equals(accounts.get(key(expected.name())))) {
            return false;
        }
        put(new Account(expected.name(), newHash, expected.registeredAt()));
        return true;
    }

    public synchronized Optional<Account> remove(String name) throws IOException {
        Account removed = accounts.remove(key(name));
        if (removed != null) {
            try {
                save();
            } catch (IOException e) {
                accounts.put(key(name), removed);
                throw e;
            }
        }
        return Optional.ofNullable(removed);
    }

    private void put(Account account) throws IOException {
        Account previous = accounts.put(key(account.name()), account);
        try {
            save();
        } catch (IOException e) {
            if (previous == null) {
                accounts.remove(key(account.name()));
            } else {
                accounts.put(key(account.name()), previous);
            }
            throw e;
        }
    }

    private void save() throws IOException {
        FileFormat data = new FileFormat();
        data.accounts = accounts.values().stream().map(StoredAccount::new).toList();
        SecureFiles.writePrivate(file, GSON.toJson(data));
    }

    public static String key(String name) {
        return name.toLowerCase(Locale.ROOT);
    }

    private static final class FileFormat {
        int version = 1;
        List<StoredAccount> accounts;
    }

    private static final class StoredAccount {
        String name;
        String passwordHash;
        String registeredAt;

        StoredAccount(Account account) {
            this.name = account.name();
            this.passwordHash = account.hash();
            this.registeredAt = account.registeredAt();
        }
    }
}
