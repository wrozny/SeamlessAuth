package seamlessauth.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.Assume;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import seamlessauth.core.CredentialStore.Trust;

public class StoresTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();
    private final PasswordHasher hasher = new PasswordHasher(1000);

    private Path file(String name) {
        return folder.getRoot().toPath().resolve("sub").resolve(name);
    }

    private static byte[] key(int value) {
        byte[] key = new byte[32];
        key[0] = (byte) value;
        return key;
    }

    @Test
    public void accountsPersistAndIgnoreCase() throws Exception {
        AccountStore store = AccountStore.load(file("accounts.json"));
        assertTrue(store.register("Steve", hasher.hash("password1")));
        assertFalse(store.register("sTEVE", hasher.hash("password2")));

        AccountStore reloaded = AccountStore.load(file("accounts.json"));
        assertEquals("Steve", reloaded.find("steve").orElseThrow().name());
        assertTrue(hasher.verify("password1", reloaded.find("STEVE").orElseThrow().hash()));
        assertFalse(Files.readString(file("accounts.json")).contains("password1"));
    }

    @Test
    public void unlockRemovesHashAndFreesName() throws Exception {
        AccountStore store = AccountStore.load(file("accounts.json"));
        String hash = hasher.hash("password1");
        store.register("Steve", hash);
        assertEquals("Steve", store.remove("steve").orElseThrow().name());
        assertEquals(Optional.empty(), store.remove("steve"));
        assertFalse(Files.readString(file("accounts.json")).contains(hash));
        assertEquals(List.of(), AccountStore.load(file("accounts.json")).names());
        assertTrue(store.register("Steve", hasher.hash("password2")));
    }

    @Test
    public void hashUpgradeDoesNotReviveUnlockedAccount() throws Exception {
        AccountStore store = AccountStore.load(file("accounts.json"));
        store.register("Steve", hasher.hash("password1"));
        AccountStore.Account seen = store.find("Steve").orElseThrow();
        store.remove("Steve");
        assertFalse(store.replaceHash(seen, hasher.hash("password1")));
        assertEquals(Optional.empty(), store.find("Steve"));
    }

    @Test
    public void changedPasswordReplacesTheOldOne() throws Exception {
        AccountStore store = AccountStore.load(file("accounts.json"));
        store.register("Steve", hasher.hash("password1"));
        AccountStore.Account before = store.find("Steve").orElseThrow();
        assertTrue(store.replaceHash(before, hasher.hash("password2")));
        assertFalse("outdated account", store.replaceHash(before, hasher.hash("password3")));

        AccountStore.Account after = AccountStore.load(file("accounts.json")).find("Steve").orElseThrow();
        assertTrue(hasher.verify("password2", after.hash()));
        assertFalse(hasher.verify("password1", after.hash()));
        assertEquals(before.registeredAt(), after.registeredAt());
    }

    @Test
    public void damagedAccountFileIsFatal() throws Exception {
        for (String content : new String[] {"", "{", "{}", "{\"accounts\":[{\"name\":\"Steve\"}]}"}) {
            Files.createDirectories(file("x").getParent());
            Files.writeString(file("accounts.json"), content);
            assertThrows(content, IOException.class, () -> AccountStore.load(file("accounts.json")));
        }
    }

    @Test
    public void secretFilesArePrivate() throws Exception {
        CredentialStore.load(file("credentials.json")).confirm(key(1), "Steve", "password1");
        Assume.assumeTrue(Files.getFileStore(folder.getRoot().toPath()).supportsFileAttributeView("posix"));
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(file("credentials.json"))));
        assertEquals("rwx------", PosixFilePermissions.toString(Files.getPosixFilePermissions(file("x").getParent())));
    }

    @Test
    public void trustDecisions() throws Exception {
        CredentialStore store = CredentialStore.load(file("credentials.json"));
        assertEquals(Trust.FIRST_USE, store.check("a:25565", key(1)));
        store.trust("a:25565", key(1));
        assertEquals(Trust.TRUSTED, store.check("a:25565", key(1)));
        assertEquals("relay or moved server", Trust.NEW_ADDRESS, store.check("evil:25565", key(1)));
        assertEquals("impostor or reinstalled server", Trust.KEY_CHANGED, store.check("a:25565", key(2)));
        assertEquals(Trust.FIRST_USE, store.check("b:25565", key(2)));

        store.trust("a:25565", key(2));
        CredentialStore reloaded = CredentialStore.load(file("credentials.json"));
        assertEquals(Trust.TRUSTED, reloaded.check("a:25565", key(2)));
        assertEquals(Trust.KEY_CHANGED, reloaded.check("a:25565", key(1)));
    }

    @Test
    public void passwordsAreSeparatePerServerAndName() throws Exception {
        CredentialStore store = CredentialStore.load(file("credentials.json"));
        store.confirm(key(1), "Steve", "password1");
        assertEquals(Optional.of("password1"), store.password(key(1), "steve"));
        assertEquals(Optional.empty(), store.password(key(2), "Steve"));
        assertEquals(Optional.empty(), store.password(key(1), "Alex"));
    }

    @Test
    public void pendingPasswordSurvivesCrash() throws Exception {
        CredentialStore.load(file("credentials.json")).savePending(key(1), "Steve", "password1");
        CredentialStore afterCrash = CredentialStore.load(file("credentials.json"));
        assertEquals(Trust.FIRST_USE, afterCrash.check("a:25565", key(1)));
        assertEquals(Optional.of("password1"), afterCrash.password(key(1), "Steve"));
        afterCrash.confirm(key(1), "Steve", "password1");
        assertFalse(Files.readString(file("credentials.json")).contains("pending"));
    }

    @Test
    public void interruptedChangeKeepsBothPasswords() throws Exception {
        CredentialStore store = CredentialStore.load(file("credentials.json"));
        store.confirm(key(1), "Steve", "password1");
        assertEquals(Optional.empty(), store.pending(key(1), "Steve"));
        store.savePending(key(1), "Steve", "password2");

        CredentialStore afterCrash = CredentialStore.load(file("credentials.json"));
        assertEquals(Optional.of("password1"), afterCrash.password(key(1), "Steve"));
        assertEquals(Optional.of("password2"), afterCrash.pending(key(1), "steve"));
        afterCrash.confirm(key(1), "Steve", "password1");
        assertEquals("refused change", Optional.empty(), afterCrash.pending(key(1), "Steve"));
        assertEquals(Optional.of("password1"), afterCrash.password(key(1), "Steve"));
    }

    @Test
    public void savedPasswordsAreListed() throws Exception {
        CredentialStore store = CredentialStore.load(file("credentials.json"));
        assertEquals(List.of(), store.all());
        store.trust("empty:25565", key(3));
        store.confirm(key(1), "Steve", "password1");
        store.trust("a:25565", key(1));
        store.savePending(key(2), "Alex", "password2");

        List<CredentialStore.Saved> all = store.all();
        assertEquals(2, all.size());
        CredentialStore.Saved steve = all.stream().filter(saved -> saved.belongsTo(key(1), "STEVE")).findFirst().orElseThrow();
        assertEquals(List.of("a:25565"), steve.addresses());
        assertEquals("password1", steve.password());
        assertFalse(steve.belongsTo(key(2), "Steve"));
        assertFalse(steve.toString().contains("password1"));
        assertTrue(all.stream().anyMatch(saved -> saved.password().equals("password2")));
    }

    @Test
    public void onlyOneConnectionCanOwnAName() {
        NameClaims<String> claims = new NameClaims<>();
        assertEquals(List.of(), claims.enter("Steve", "victim"));
        assertEquals("earlier connections", List.of("victim"), claims.enter("steve", "attacker"));
        assertEquals(Optional.of(List.of("attacker")), claims.authenticate("Steve", "victim"));
        assertEquals(Optional.empty(), claims.authenticate("steve", "attacker"));
        assertEquals(Optional.of("victim"), claims.owner("STEVE"));
        claims.leave("steve", "attacker");
        assertEquals(Optional.of("victim"), claims.owner("Steve"));
        claims.leave("Steve", "victim");
        assertEquals(Optional.empty(), claims.owner("Steve"));
        assertEquals("closed connection", Optional.empty(), claims.authenticate("Steve", "victim"));
    }

    @Test
    public void confirmedPasswordTakesANameOver() {
        NameClaims<String> claims = new NameClaims<>();
        assertEquals(List.of(), claims.takeOver("Steve", "lost connection"));
        claims.enter("steve", "attacker");
        assertEquals(List.of("lost connection", "attacker"), claims.takeOver("Steve", "returning"));
        assertEquals(Optional.of("returning"), claims.owner("steve"));
        claims.leave("Steve", "lost connection");
        assertEquals("a late goodbye changes nothing", Optional.of("returning"), claims.owner("steve"));
    }

    @Test
    public void limiterUsesSlidingWindow() {
        AtomicLong now = new AtomicLong();
        AttemptLimiter limiter = new AttemptLimiter(2, 100, now::get);
        limiter.record("ip");
        now.set(60);
        limiter.record("ip");
        assertTrue(limiter.isBlocked("ip"));
        assertFalse(limiter.isBlocked("other"));
        now.set(101);
        assertFalse(limiter.isBlocked("ip"));
        limiter.record("ip");
        assertTrue(limiter.isBlocked("ip"));
        limiter.clear("ip");
        assertFalse(limiter.isBlocked("ip"));

        AttemptLimiter off = new AttemptLimiter(0, 100, now::get);
        off.record("ip");
        assertFalse(off.isBlocked("ip"));
    }
}
