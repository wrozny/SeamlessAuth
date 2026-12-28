package seamlessauth.core;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Locale;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Encrypts one login, registration or password change request to the server's long-term key.
 *
 * <p>Offline-mode Minecraft connections are not encrypted, so the password must not travel in the clear.
 * The key is derived from two X25519 exchanges: client-ephemeral with server-static (only the real server
 * can read the request or answer it) and client-ephemeral with server-ephemeral (a server key stolen later
 * does not decrypt recorded logins). Every value both sides saw, and the player name, is bound into the
 * key, so a request cannot be replayed on another connection or for another name.
 */
public final class Handshake {
    public static final int NONCE_BYTES = 32;
    private static final byte[] LABEL = "seamlessauth-v1".getBytes(StandardCharsets.UTF_8);
    private static final int IV_BYTES = 12;
    private static final int TAG_BYTES = 16;
    /** Requests are padded to a fixed size so that the packet does not reveal the password length. */
    private static final int PASSWORD_BYTES = Passwords.MAX_LENGTH * 4;
    private static final int REQUEST_BYTES = 1 + 2 * (2 + PASSWORD_BYTES);
    public static final int SEALED_REQUEST_BYTES = IV_BYTES + REQUEST_BYTES + TAG_BYTES;
    public static final int SEALED_REPLY_BYTES = IV_BYTES + 1 + TAG_BYTES;
    private static final SecureRandom RANDOM = new SecureRandom();

    private Handshake() {}

    /** What the server announces when a player joins. */
    public record Hello(boolean registered, byte[] serverKey, byte[] serverEphemeral, byte[] nonce) {
        public Hello {
            if (serverKey.length != X25519.KEY_BYTES || serverEphemeral.length != X25519.KEY_BYTES
                    || nonce.length != NONCE_BYTES) {
                throw new IllegalArgumentException("Bad hello");
            }
        }
    }

    /** The encrypted request the client sends. */
    public record Sealed(byte[] clientEphemeral, byte[] ciphertext) {
        public Sealed {
            if (clientEphemeral.length != X25519.KEY_BYTES || ciphertext.length != SEALED_REQUEST_BYTES) {
                throw new IllegalArgumentException("Bad request");
            }
        }
    }

    /** Sent by ordinal: add new values only at the end, and raise the protocol version. */
    public enum Operation { LOGIN, REGISTER, CHANGE }

    /** The new password is empty unless the operation is CHANGE. */
    public record Request(Operation operation, String password, String newPassword) {
        public static Request login(String password) {
            return new Request(Operation.LOGIN, password, "");
        }

        public static Request register(String password) {
            return new Request(Operation.REGISTER, password, "");
        }

        public static Request change(String password, String newPassword) {
            return new Request(Operation.CHANGE, password, newPassword);
        }

        /** A password in the logs would be a leak, and records print their fields by default. */
        @Override
        public String toString() {
            return "Request[" + operation + "]";
        }
    }

    /** Server half; one per connection. */
    public static final class Server {
        private final ServerIdentity identity;
        private final KeyPair ephemeral = X25519.generate();
        private final String playerName;
        private final Hello hello;

        public Server(ServerIdentity identity, String playerName, boolean registered) {
            byte[] nonce = new byte[NONCE_BYTES];
            RANDOM.nextBytes(nonce);
            this.identity = identity;
            this.playerName = playerName;
            this.hello = new Hello(registered, identity.publicKey(), X25519.rawPublic(ephemeral.getPublic()), nonce);
        }

        public Hello hello() {
            return hello;
        }

        public Opened open(Sealed sealed) throws GeneralSecurityException {
            Keys keys = Keys.derive(
                    X25519.agree(identity.privateKey(), sealed.clientEphemeral()),
                    X25519.agree(ephemeral.getPrivate(), sealed.clientEphemeral()),
                    transcript(hello, sealed.clientEphemeral(), playerName));
            return new Opened(decodeRequest(keys.decrypt(keys.toServer, sealed.ciphertext())), keys);
        }
    }

    /** A decrypted request, plus the only key that can answer it. */
    public static final class Opened {
        private final Request request;
        private final Keys keys;

        private Opened(Request request, Keys keys) {
            this.request = request;
            this.keys = keys;
        }

        public Request request() {
            return request;
        }

        public byte[] sealReply(AuthStatus status) throws GeneralSecurityException {
            return keys.encrypt(keys.toClient, new byte[] {(byte) status.ordinal()});
        }
    }

    /** Client half; one per attempt. */
    public static final class Client {
        private final Keys keys;
        private final Sealed sealed;

        public Client(Hello hello, String playerName, Request request) throws GeneralSecurityException {
            KeyPair ephemeral = X25519.generate();
            byte[] ephemeralPublic = X25519.rawPublic(ephemeral.getPublic());
            this.keys = Keys.derive(
                    X25519.agree(ephemeral.getPrivate(), hello.serverKey()),
                    X25519.agree(ephemeral.getPrivate(), hello.serverEphemeral()),
                    transcript(hello, ephemeralPublic, playerName));
            this.sealed = new Sealed(ephemeralPublic, keys.encrypt(keys.toServer, encodeRequest(request)));
        }

        public Sealed sealed() {
            return sealed;
        }

        /** Succeeds only if the reply comes from the holder of the server's private key. */
        public AuthStatus openReply(byte[] ciphertext) throws GeneralSecurityException {
            byte[] reply = keys.decrypt(keys.toClient, ciphertext);
            AuthStatus[] values = AuthStatus.values();
            if (reply.length != 1 || reply[0] < 0 || reply[0] >= values.length) {
                throw new GeneralSecurityException("Bad reply");
            }
            return values[reply[0]];
        }
    }

    private static byte[] encodeRequest(Request request) {
        boolean change = request.operation() == Operation.CHANGE;
        if (!Passwords.isWellFormed(request.password())
                || (change ? !Passwords.isWellFormed(request.newPassword()) : !request.newPassword().isEmpty())) {
            throw new IllegalArgumentException("Bad password");
        }
        ByteBuffer buffer = ByteBuffer.allocate(REQUEST_BYTES);
        buffer.put((byte) request.operation().ordinal());
        putPassword(buffer, request.password());
        putPassword(buffer, request.newPassword());
        return buffer.array();
    }

    private static void putPassword(ByteBuffer buffer, String password) {
        byte[] bytes = password.getBytes(StandardCharsets.UTF_8);
        buffer.putShort((short) bytes.length).put(bytes);
    }

    private static String getPassword(ByteBuffer buffer) throws GeneralSecurityException {
        int length = buffer.getShort();
        if (length < 0 || length > PASSWORD_BYTES) {
            throw new GeneralSecurityException("Bad request");
        }
        byte[] bytes = new byte[length];
        buffer.get(bytes);
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private static Request decodeRequest(byte[] plain) throws GeneralSecurityException {
        ByteBuffer buffer = ByteBuffer.wrap(plain);
        if (plain.length != REQUEST_BYTES) {
            throw new GeneralSecurityException("Bad request length");
        }
        byte operation = buffer.get();
        Operation[] operations = Operation.values();
        if (operation < 0 || operation >= operations.length) {
            throw new GeneralSecurityException("Bad request");
        }
        return new Request(operations[operation], getPassword(buffer), getPassword(buffer));
    }

    private static byte[] transcript(Hello hello, byte[] clientEphemeral, String playerName) throws GeneralSecurityException {
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        data.writeBytes(LABEL);
        data.write(hello.registered() ? 1 : 0);
        data.writeBytes(hello.serverKey());
        data.writeBytes(hello.serverEphemeral());
        data.writeBytes(hello.nonce());
        data.writeBytes(clientEphemeral);
        // Everything above has a fixed length, so the name needs no length prefix.
        data.writeBytes(playerName.toLowerCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8));
        return MessageDigest.getInstance("SHA-256").digest(data.toByteArray());
    }

    private static final class Keys {
        private final byte[] toServer;
        private final byte[] toClient;
        private final byte[] transcript;

        private Keys(byte[] toServer, byte[] toClient, byte[] transcript) {
            this.toServer = toServer;
            this.toClient = toClient;
            this.transcript = transcript;
        }

        static Keys derive(byte[] staticSecret, byte[] ephemeralSecret, byte[] transcript) throws GeneralSecurityException {
            byte[] secret = Arrays.copyOf(staticSecret, staticSecret.length + ephemeralSecret.length);
            System.arraycopy(ephemeralSecret, 0, secret, staticSecret.length, ephemeralSecret.length);
            byte[] master = Hkdf.extract(transcript, secret);
            return new Keys(
                    Hkdf.expand(master, "client to server".getBytes(StandardCharsets.UTF_8), 32),
                    Hkdf.expand(master, "server to client".getBytes(StandardCharsets.UTF_8), 32),
                    transcript);
        }

        byte[] encrypt(byte[] key, byte[] plain) throws GeneralSecurityException {
            byte[] iv = new byte[IV_BYTES];
            RANDOM.nextBytes(iv);
            byte[] sealed = cipher(Cipher.ENCRYPT_MODE, key, iv).doFinal(plain);
            byte[] output = Arrays.copyOf(iv, IV_BYTES + sealed.length);
            System.arraycopy(sealed, 0, output, IV_BYTES, sealed.length);
            return output;
        }

        byte[] decrypt(byte[] key, byte[] sealed) throws GeneralSecurityException {
            if (sealed.length < IV_BYTES + TAG_BYTES) {
                throw new GeneralSecurityException("Ciphertext too short");
            }
            return cipher(Cipher.DECRYPT_MODE, key, Arrays.copyOf(sealed, IV_BYTES))
                    .doFinal(sealed, IV_BYTES, sealed.length - IV_BYTES);
        }

        private Cipher cipher(int mode, byte[] key, byte[] iv) throws GeneralSecurityException {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(mode, new SecretKeySpec(key, "AES"), new GCMParameterSpec(TAG_BYTES * 8, iv));
            cipher.updateAAD(transcript);
            return cipher;
        }
    }
}
