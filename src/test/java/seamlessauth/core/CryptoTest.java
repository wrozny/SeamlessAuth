package seamlessauth.core;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.util.HexFormat;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class CryptoTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();
    private ServerIdentity identity;

    @Before
    public void createIdentity() throws Exception {
        identity = ServerIdentity.loadOrCreate(folder.getRoot().toPath().resolve("identity.json"));
    }

    @Test
    public void hkdfMatchesRfc5869() throws Exception {
        HexFormat hex = HexFormat.of();
        byte[] prk = Hkdf.extract(hex.parseHex("000102030405060708090a0b0c"), hex.parseHex("0b".repeat(22)));
        assertEquals("077709362c2e32df0ddc3f0dc47bba6390b6c73bb50f9c3122ec844ad7c2b3e5", hex.formatHex(prk));
        assertEquals("3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865",
                hex.formatHex(Hkdf.expand(prk, hex.parseHex("f0f1f2f3f4f5f6f7f8f9"), 42)));
    }

    @Test
    public void x25519MatchesRfc7748() throws Exception {
        HexFormat hex = HexFormat.of();
        byte[] der = hex.parseHex("302e020100300506032b656e04220420"
                + "77076d0a7318a57d3c16c17251b26645df4c2f87ebc0992ab177fba51db92c2a");
        var alice = java.security.KeyFactory.getInstance("X25519")
                .generatePrivate(new java.security.spec.PKCS8EncodedKeySpec(der));
        byte[] bobPublic = hex.parseHex("de9edb7d7b7dc1b4d35b61c2ece435373f8343c85b78674dadfc7e146f882b4f");
        assertEquals("4a5d9d5ba4ce2de1728e3bf480350f25e07e21c947d19e3376f09b3c1e161742",
                hex.formatHex(X25519.agree(alice, bobPublic)));
    }

    @Test
    public void rejectsSmallOrderPoint() {
        assertThrows(GeneralSecurityException.class, () -> X25519.agree(X25519.generate().getPrivate(), new byte[32]));
    }

    @Test
    public void passwordHashing() {
        PasswordHasher hasher = new PasswordHasher(1000);
        String hash = hasher.hash("zażółć-gęślą");
        assertTrue(hasher.verify("zażółć-gęślą", hash));
        assertFalse(hasher.verify("zazolc-gesla", hash));
        assertNotEquals("salts must differ", hash, hasher.hash("zażółć-gęślą"));
        assertFalse(hash.contains("za"));
        assertTrue(new PasswordHasher(2000).needsRehash(hash));
        assertTrue(new PasswordHasher(2000).verify("zażółć-gęślą", hash));
        assertThrows(IllegalArgumentException.class, () -> hasher.verify("x", "plaintext"));
    }

    @Test
    public void pbkdf2MatchesReference() {
        // Computed independently with Python's hashlib.pbkdf2_hmac('sha512', b'password', b'saltsaltsaltsalt', 1000, 32).
        String encoded = "pbkdf2-sha512$1000$c2FsdHNhbHRzYWx0c2FsdA$715rqIr5dXOVPpBhqqsugl037zT5bWJTWYmZtIcK8hA";
        assertTrue(new PasswordHasher(1000).verify("password", encoded));
    }

    @Test
    public void requestAndReplyRoundTrip() throws Exception {
        String password = Passwords.generate();
        Handshake.Server server = new Handshake.Server(identity, "Steve", false);
        Handshake.Client client = new Handshake.Client(server.hello(), "steve", Handshake.Request.register(password));
        Handshake.Opened opened = server.open(client.sealed());
        assertEquals(Handshake.Operation.REGISTER, opened.request().operation());
        assertEquals(password, opened.request().password());
        for (AuthStatus status : AuthStatus.values()) {
            byte[] reply = opened.sealReply(status);
            assertEquals(Handshake.SEALED_REPLY_BYTES, reply.length);
            assertEquals(status, client.openReply(reply));
        }
    }

    @Test
    public void packetDoesNotContainPasswordOrItsLength() throws Exception {
        Handshake.Server server = new Handshake.Server(identity, "Steve", true);
        String longest = "ą".repeat(Passwords.MAX_LENGTH);
        for (String password : new String[] {"hunter2hunter2", longest}) {
            var sealed = new Handshake.Client(server.hello(), "Steve", Handshake.Request.login(password)).sealed();
            assertEquals(Handshake.SEALED_REQUEST_BYTES, sealed.ciphertext().length);
            String wire = new String(sealed.ciphertext(), StandardCharsets.ISO_8859_1);
            assertFalse(wire.contains("hunter2"));
            assertEquals(password, server.open(sealed).request().password());
        }
    }

    @Test
    public void passwordChangeRoundTrip() throws Exception {
        Handshake.Server server = new Handshake.Server(identity, "Steve", true);
        String longest = "\u0105".repeat(Passwords.MAX_LENGTH);
        var client = new Handshake.Client(server.hello(), "Steve", Handshake.Request.change("password1", longest));
        assertEquals("same size as a login", Handshake.SEALED_REQUEST_BYTES, client.sealed().ciphertext().length);
        Handshake.Request request = server.open(client.sealed()).request();
        assertEquals(Handshake.Request.change("password1", longest), request);
        assertFalse(request.toString().contains("password1"));
        assertThrows(IllegalArgumentException.class,
                () -> new Handshake.Client(server.hello(), "Steve", Handshake.Request.change("password1", "")));
    }

    @Test
    public void requestCannotBeReplayedOrRedirected() throws Exception {
        Handshake.Server first = new Handshake.Server(identity, "Steve", true);
        var sealed = new Handshake.Client(first.hello(), "Steve", Handshake.Request.login("password1")).sealed();
        assertThrows("another connection", GeneralSecurityException.class,
                () -> new Handshake.Server(identity, "Steve", true).open(sealed));

        Handshake.Server other = new Handshake.Server(identity, "Steve", true);
        var wrongName = new Handshake.Client(other.hello(), "Alex", Handshake.Request.login("password1")).sealed();
        assertThrows("another name", GeneralSecurityException.class, () -> other.open(wrongName));

        byte[] damaged = sealed.ciphertext().clone();
        damaged[40] ^= 1;
        assertThrows("modified packet", GeneralSecurityException.class,
                () -> first.open(new Handshake.Sealed(sealed.clientEphemeral(), damaged)));
    }

    @Test
    public void impostorWithCopiedPublicKeyLearnsNothing() throws Exception {
        Path file = folder.getRoot().toPath().resolve("impostor.json");
        Handshake.Server impostor = new Handshake.Server(ServerIdentity.loadOrCreate(file), "Steve", true);
        Handshake.Hello forged = new Handshake.Hello(true, identity.publicKey(),
                impostor.hello().serverEphemeral(), impostor.hello().nonce());
        var client = new Handshake.Client(forged, "Steve", Handshake.Request.login("password1"));
        assertThrows(GeneralSecurityException.class, () -> impostor.open(client.sealed()));
        assertThrows(GeneralSecurityException.class, () -> client.openReply(new byte[Handshake.SEALED_REPLY_BYTES]));
    }

    @Test
    public void identitySurvivesRestartAndDamageIsFatal() throws Exception {
        Path file = folder.getRoot().toPath().resolve("identity.json");
        assertArrayEquals(identity.publicKey(), ServerIdentity.loadOrCreate(file).publicKey());
        java.nio.file.Files.writeString(file, "{}");
        assertThrows(java.io.IOException.class, () -> ServerIdentity.loadOrCreate(file));
        java.nio.file.Files.writeString(file, "");
        assertThrows(java.io.IOException.class, () -> ServerIdentity.loadOrCreate(file));
    }

    @Test
    public void generatedPasswordsAreStrongAndTypeable() {
        String password = Passwords.generate();
        assertEquals(24, password.length());
        for (int i = 0; i < 500; i++) {
            assertTrue(Passwords.generate().matches("[A-Za-z0-9&&[^Il1Oo0]]+"));
        }
        assertEquals("every character once", 56, Passwords.ALPHABET.chars().distinct().count());
        assertNotEquals(password, Passwords.generate());
        assertTrue(Passwords.isAcceptable(password, "Steve", 8));
        assertFalse(Passwords.isAcceptable("short", "Steve", 8));
        assertFalse(Passwords.isAcceptable("SteveSteve", "stevesteve", 8));
        assertFalse(Passwords.isWellFormed("two words"));
        assertFalse(Passwords.isWellFormed("x".repeat(Passwords.MAX_LENGTH + 1)));
    }
}
