package puregero.multipaper.mastermessagingprotocol.secure;

import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.Mac;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.interfaces.XECPublicKey;
import java.security.spec.NamedParameterSpec;
import java.security.spec.XECPublicKeySpec;
import java.util.Arrays;

/**
 * The handshake Noise_NNpsk2_25519_AESGCM_SHA256 of the Noise Protocol Framework (noiseprotocol.org, revision 34):
 * fresh X25519 keys for every connection, and the password as the pre-shared key both sides have to know.
 */
public final class NoiseHandshake {

    private static final byte[] NAME = "Noise_NNpsk2_25519_AESGCM_SHA256".getBytes(StandardCharsets.US_ASCII);
    private static final int KEY = 32;

    private final boolean initiator;
    private final byte[] psk;
    private final KeyPair own;
    private byte[] chainingKey = NAME.clone(); // exactly 32 bytes long, so it is not hashed
    private byte[] hash = NAME.clone();
    private CipherState cipher;
    private byte[] remote;

    public NoiseHandshake(boolean initiator, byte[] prologue, byte[] psk) throws GeneralSecurityException {
        this(initiator, prologue, psk, KeyPairGenerator.getInstance("X25519").generateKeyPair());
    }

    NoiseHandshake(boolean initiator, byte[] prologue, byte[] psk, KeyPair own) throws GeneralSecurityException {
        this.initiator = initiator;
        this.psk = psk;
        this.own = own;
        mixHash(prologue);
    }

    /** The key for a password; slow on purpose, so that guessing takes long. */
    public static byte[] key(String password) {
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(new PBEKeySpec(password.toCharArray(),
                    "MultiPaper cluster".getBytes(StandardCharsets.US_ASCII), 600_000, KEY * 8)).getEncoded();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** First message by the initiator, second one by the responder. */
    public byte[] write(byte[] payload) throws GeneralSecurityException {
        byte[] key = encode((XECPublicKey) own.getPublic());
        mixHash(key);
        mixKey(key);
        if (!initiator) {
            mixKey(agree());
            mixKeyAndHash(psk);
        }
        byte[] sealed = cipher.encrypt(hash, payload);
        mixHash(sealed);
        return ByteBuffer.allocate(key.length + sealed.length).put(key).put(sealed).array();
    }

    /** Fails if the other side does not know the password (second message) or somebody changed something. */
    public byte[] read(byte[] message) throws GeneralSecurityException {
        if (message.length < KEY + 16) {
            throw new GeneralSecurityException("Handshake message is too short");
        }
        remote = Arrays.copyOf(message, KEY);
        mixHash(remote);
        mixKey(remote);
        if (initiator) {
            mixKey(agree());
            mixKeyAndHash(psk);
        }
        byte[] sealed = Arrays.copyOfRange(message, KEY, message.length);
        byte[] payload = cipher.decrypt(hash, sealed);
        mixHash(sealed);
        return payload;
    }

    /** After both messages: the ciphers for sending and receiving. */
    public CipherState[] split() throws GeneralSecurityException {
        byte[][] keys = hkdf(chainingKey, new byte[0], 2);
        CipherState first = new CipherState(keys[0]);
        CipherState second = new CipherState(keys[1]);
        return initiator ? new CipherState[] {first, second} : new CipherState[] {second, first};
    }

    private byte[] agree() throws GeneralSecurityException {
        byte[] reversed = new byte[KEY];
        for (int i = 0; i < KEY; i++) {
            reversed[i] = remote[KEY - 1 - i];
        }
        reversed[0] &= 0x7F;
        KeyAgreement agreement = KeyAgreement.getInstance("X25519");
        agreement.init(own.getPrivate());
        agreement.doPhase(KeyFactory.getInstance("X25519").generatePublic(new XECPublicKeySpec(NamedParameterSpec.X25519, new BigInteger(1, reversed))), true);
        return agreement.generateSecret();
    }

    private static byte[] encode(XECPublicKey key) {
        byte[] number = key.getU().toByteArray();
        byte[] encoded = new byte[KEY];
        for (int i = 0; i < Math.min(number.length, KEY); i++) {
            encoded[i] = number[number.length - 1 - i];
        }
        return encoded;
    }

    private void mixHash(byte[] data) throws GeneralSecurityException {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        digest.update(hash);
        hash = digest.digest(data);
    }

    private void mixKey(byte[] material) throws GeneralSecurityException {
        byte[][] keys = hkdf(chainingKey, material, 2);
        chainingKey = keys[0];
        cipher = new CipherState(keys[1]);
    }

    private void mixKeyAndHash(byte[] material) throws GeneralSecurityException {
        byte[][] keys = hkdf(chainingKey, material, 3);
        chainingKey = keys[0];
        mixHash(keys[1]);
        cipher = new CipherState(keys[2]);
    }

    private static byte[][] hkdf(byte[] key, byte[] material, int outputs) throws GeneralSecurityException {
        byte[] secret = hmac(key, material);
        byte[][] keys = new byte[outputs][];
        byte[] previous = new byte[0];
        for (int i = 0; i < outputs; i++) {
            previous = hmac(secret, ByteBuffer.allocate(previous.length + 1).put(previous).put((byte) (i + 1)).array());
            keys[i] = previous;
        }
        return keys;
    }

    private static byte[] hmac(byte[] key, byte[] data) throws GeneralSecurityException {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key, "HmacSHA256"));
        return mac.doFinal(data);
    }

    /** One direction of a connection. The counter makes repeated, dropped or reordered messages fail. */
    public static final class CipherState {
        private final SecretKeySpec key;
        private final Cipher aes;
        private long counter;

        CipherState(byte[] key) throws GeneralSecurityException {
            this.key = new SecretKeySpec(key, "AES");
            this.aes = Cipher.getInstance("AES/GCM/NoPadding");
        }

        public byte[] encrypt(byte[] associated, byte[] plain) throws GeneralSecurityException {
            return run(Cipher.ENCRYPT_MODE, associated, plain);
        }

        public byte[] decrypt(byte[] associated, byte[] sealed) throws GeneralSecurityException {
            return run(Cipher.DECRYPT_MODE, associated, sealed);
        }

        private byte[] run(int mode, byte[] associated, byte[] data) throws GeneralSecurityException {
            aes.init(mode, key, new GCMParameterSpec(128, ByteBuffer.allocate(12).putInt(0).putLong(counter).array()));
            aes.updateAAD(associated);
            byte[] result = aes.doFinal(data);
            counter++;
            return result;
        }
    }
}
