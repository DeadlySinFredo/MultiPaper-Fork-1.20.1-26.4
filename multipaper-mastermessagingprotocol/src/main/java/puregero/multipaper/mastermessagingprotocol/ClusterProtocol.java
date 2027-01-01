package puregero.multipaper.mastermessagingprotocol;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;

/**
 * What a client (a game server or another master) and a master say to each other before anything else:
 * <pre>
 * client: HANDSHAKE  clientNonce, kind, name
 * master: STATUS     masterNonce, proof of the master, state
 * client: LOGIN      proof of the client
 * </pre>
 * With a password all of this and everything after it is encrypted by {@link puregero.multipaper.mastermessagingprotocol.secure.SecureChannelHandler},
 * which only lets those in who know it; the proofs here also catch a side that has a password while the other has none.
 */
public final class ClusterProtocol {

    public static final byte HANDSHAKE = 1;
    public static final byte LOGIN = 2;
    public static final byte STATUS_REQUEST = 3;
    public static final byte REPLICATE = 4;
    public static final byte ACKNOWLEDGE = 5;
    public static final byte WANT = 6;
    public static final byte SYNCED = 7;
    public static final byte STATUS = 8;
    public static final byte OPERATION = 9;
    public static final byte VOTE_REQUEST = 10;
    public static final byte VOTE = 11;
    public static final byte EPOCH = 12;

    public static final byte KIND_SERVER = 1;
    public static final byte KIND_MASTER = 2;

    private ClusterProtocol() {
    }

    /**
     * An epoch says how new a copy of the worlds is. Its upper half is the term, which grows each time a master becomes the
     * active one; its lower half grows each time the active master goes on without one of its copies.
     */
    public static long term(long epoch) {
        return epoch >>> 32;
    }

    public static long firstEpoch(long term) {
        return term << 32;
    }

    public static String describe(long epoch) {
        return term(epoch) + "." + (int) epoch;
    }

    /**
     * The state of a master as it tells it to others.
     *
     * @param epoch how new its files are
     * @param known the newest epoch it has heard of
     * @param term the newest term it has voted in
     * @param seesActive whether it is connected to the active master or is it itself
     */
    public record State(String id, long epoch, long known, long term, boolean active, boolean synced, boolean hasData, boolean seesActive) {
        public void write(DataOutputStream out) throws IOException {
            out.writeUTF(id);
            out.writeLong(epoch);
            out.writeLong(known);
            out.writeLong(term);
            out.writeBoolean(active);
            out.writeBoolean(synced);
            out.writeBoolean(hasData);
            out.writeBoolean(seesActive);
        }

        public static State read(DataInputStream in) throws IOException {
            return new State(in.readUTF(), in.readLong(), in.readLong(), in.readLong(), in.readBoolean(), in.readBoolean(), in.readBoolean(), in.readBoolean());
        }
    }

    public interface Writer {
        void write(DataOutputStream out) throws IOException;
    }

    public static byte[] message(byte type, Writer writer) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try {
            DataOutputStream out = new DataOutputStream(bytes);
            out.writeByte(type);
            writer.write(out);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return bytes.toByteArray();
    }

    public static DataInputStream read(byte[] payload) {
        return new DataInputStream(new ByteArrayInputStream(payload));
    }

    public static byte[] nonce() {
        byte[] nonce = new byte[16];
        new SecureRandom().nextBytes(nonce);
        return nonce;
    }

    public static void writeBytes(DataOutputStream out, byte[] bytes) throws IOException {
        out.writeInt(bytes.length);
        out.write(bytes);
    }

    public static byte[] readBytes(DataInputStream in) throws IOException {
        int length = in.readInt();
        if (length < 0 || length > in.available()) {
            throw new IOException("Invalid length " + length);
        }
        return in.readNBytes(length);
    }

    public static byte[] masterProof(String password, byte[] clientNonce, byte[] masterNonce) {
        return proof(password, "master", clientNonce, masterNonce, "");
    }

    public static byte[] clientProof(String password, byte[] clientNonce, byte[] masterNonce, String name) {
        return proof(password, "client", clientNonce, masterNonce, name);
    }

    public static boolean matches(byte[] expected, byte[] actual) {
        return MessageDigest.isEqual(expected, actual);
    }

    private static byte[] proof(String password, String side, byte[] clientNonce, byte[] masterNonce, String name) {
        if (password.isEmpty()) {
            return new byte[0];
        }
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(password.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            mac.update(message((byte) 0, out -> {
                out.writeUTF(side);
                writeBytes(out, clientNonce);
                writeBytes(out, masterNonce);
                out.writeUTF(name);
            }));
            return mac.doFinal();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
