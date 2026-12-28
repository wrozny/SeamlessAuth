package seamlessauth.core;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Arrays;
import java.util.Base64;

/** The server's long-term X25519 key. Clients pin its public half, like an SSH host key. */
public final class ServerIdentity {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    private final PrivateKey privateKey;
    private final byte[] publicKey;

    private ServerIdentity(PrivateKey privateKey, byte[] publicKey) {
        this.privateKey = privateKey;
        this.publicKey = publicKey;
    }

    /** Loads the key or creates it on first start. A damaged file is an error: silently replacing it would lock out every client. */
    public static ServerIdentity loadOrCreate(Path file) throws IOException {
        if (!Files.exists(file)) {
            KeyPair pair = X25519.generate();
            FileFormat data = new FileFormat();
            data.publicKey = Base64.getEncoder().encodeToString(X25519.rawPublic(pair.getPublic()));
            data.privateKey = Base64.getEncoder().encodeToString(pair.getPrivate().getEncoded());
            SecureFiles.writePrivate(file, GSON.toJson(data));
        }
        try {
            FileFormat data = GSON.fromJson(Files.readString(file), FileFormat.class);
            byte[] publicKey = Base64.getDecoder().decode(data.publicKey);
            PrivateKey privateKey = KeyFactory.getInstance("X25519")
                    .generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(data.privateKey)));
            checkPair(privateKey, publicKey);
            return new ServerIdentity(privateKey, publicKey);
        } catch (GeneralSecurityException | RuntimeException e) {
            throw new IOException("Cannot read server key " + file + "; restore it from a backup", e);
        }
    }

    private static void checkPair(PrivateKey privateKey, byte[] publicKey) throws GeneralSecurityException {
        KeyPair probe = X25519.generate();
        byte[] ours = X25519.agree(privateKey, X25519.rawPublic(probe.getPublic()));
        byte[] theirs = X25519.agree(probe.getPrivate(), publicKey);
        if (!MessageDigest.isEqual(ours, theirs)) {
            throw new GeneralSecurityException("Public and private key do not match");
        }
    }

    public byte[] publicKey() {
        return publicKey.clone();
    }

    PrivateKey privateKey() {
        return privateKey;
    }

    public String fingerprint() {
        return fingerprint(publicKey);
    }

    /** Short form for people to compare, such as "3f2a-91bc-...". */
    public static String fingerprint(byte[] publicKey) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(publicKey);
            StringBuilder text = new StringBuilder();
            byte[] shown = Arrays.copyOf(digest, 16);
            for (int i = 0; i < shown.length; i++) {
                if (i > 0 && i % 2 == 0) {
                    text.append('-');
                }
                text.append(String.format("%02x", shown[i]));
            }
            return text.toString();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static final class FileFormat {
        int version = 1;
        String publicKey;
        String privateKey;
    }
}
