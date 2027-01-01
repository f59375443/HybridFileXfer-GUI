package top.weixiansen574.hybridfilexfer.core;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;
import javax.crypto.KeyAgreement;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import top.weixiansen574.hybridfilexfer.core.bean.ServerNetInterface;

/**
 * Version 301 authenticates the connection and each offered socket, before
 * exposing a directory. It does not encrypt the subsequent file protocol.
 * The ADB control connection is trusted only on the phone's loopback address.
 * Network peers must both know the single-use code shown on the phone.
 */
public final class SessionAuth implements AutoCloseable {
    public static final int VERSION = 301;
    public static final int LEGACY_USB_VERSION = 300;
    public static final int MAX_TRACKS = 128;
    public static final int PIN_LENGTH = 8;
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final int SIZE = 32;
    private final byte[] key;
    public final boolean usb;

    private SessionAuth(byte[] key, boolean usb) {
        this.key = key;
        this.usb = usb;
    }

    public static final class Rejected extends IOException {
        public Rejected() { super("Pairing failed"); }
    }

    public static char[] newCode() {
        char[] code = new char[PIN_LENGTH];
        for (int i = 0; i < code.length; i++) code[i] = (char) ('0' + RANDOM.nextInt(10));
        return code;
    }

    public static boolean valid(char[] code) {
        if (code == null || code.length != PIN_LENGTH) return false;
        for (char c : code) if (c < '0' || c > '9') return false;
        return true;
    }

    public static void erase(char[] code) {
        if (code != null) Arrays.fill(code, (char) 0);
    }

    public static SessionAuth client(DataInput in, DataOutput out, boolean usb, char[] code) throws IOException {
        out.writeBoolean(usb);
        if (!usb) return pair(in, out, code, true);
        byte[] key = new byte[SIZE];
        in.readFully(key);
        return new SessionAuth(key, true);
    }

    public static SessionAuth server(DataInput in, DataOutput out, boolean localUsb, char[] code) throws IOException {
        if (!in.readBoolean()) return pair(in, out, code, false);
        if (!localUsb) throw new Rejected();
        byte[] key = new byte[SIZE];
        RANDOM.nextBytes(key);
        out.write(key);
        return new SessionAuth(key, true);
    }

    // Commit neither a reusable PIN nor a plain digest of it to the wire.
    // Bind both roles and ephemeral public keys to the confirmation. The
    // service consumes its code after one attempt, whether it succeeds or not.
    private static SessionAuth pair(DataInput in, DataOutput out, char[] code, boolean client) throws IOException {
        if (!valid(code)) throw new Rejected();
        byte[] digits = new byte[PIN_LENGTH];
        byte[] secret = null;
        try {
            for (int i = 0; i < digits.length; i++) digits[i] = (byte) code[i];
            KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
            generator.initialize(new ECGenParameterSpec("secp256r1"), RANDOM);
            KeyPair keys = generator.generateKeyPair();
            byte[] mine = keys.getPublic().getEncoded();
            out.writeShort(mine.length);
            out.write(mine);
            int length = in.readUnsignedShort();
            if (length < 64 || length > 256) throw new Rejected();
            byte[] peer = new byte[length];
            in.readFully(peer);
            PublicKey other = KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(peer));
            KeyAgreement agreement = KeyAgreement.getInstance("ECDH");
            agreement.init(keys.getPrivate());
            agreement.doPhase(other, true);
            secret = agreement.generateSecret();
            byte[] key = mac(secret, "HFX301 pairing", digits, client ? mine : peer, client ? peer : mine);
            if (client) {
                out.write(mac(key, "client"));
                if (!in.readBoolean()) throw new Rejected();
                verify(in, mac(key, "server"));
            } else {
                try {
                    verify(in, mac(key, "client"));
                } catch (Rejected denied) {
                    out.writeBoolean(false);
                    throw denied;
                }
                out.writeBoolean(true);
                out.write(mac(key, "server"));
            }
            return new SessionAuth(key, false);
        } catch (GeneralSecurityException unavailable) {
            throw new Rejected();
        } finally {
            Arrays.fill(digits, (byte) 0);
            if (secret != null) Arrays.fill(secret, (byte) 0);
        }
    }

    private static byte[] mac(byte[] key, String purpose, byte[]... fields) throws IOException {
        try {
            Mac hmac = Mac.getInstance("HmacSHA256");
            hmac.init(new SecretKeySpec(key, "HmacSHA256"));
            hmac.update(purpose.getBytes(StandardCharsets.US_ASCII));
            for (byte[] part : fields) {
                hmac.update((byte) (part.length >>> 8));
                hmac.update((byte) part.length);
                hmac.update(part);
            }
            return hmac.doFinal();
        } catch (GeneralSecurityException unavailable) {
            throw new IOException("HmacSHA256 unavailable", unavailable);
        }
    }

    public static void verify(DataInput input, byte[] expected) throws IOException {
        byte[] received = new byte[SIZE];
        input.readFully(received);
        if (!MessageDigest.isEqual(received, expected)) throw new Rejected();
    }

    public byte[] offer(int count, int index, ServerNetInterface item) throws IOException {
        return mac(key, "offer", new byte[]{(byte) count, (byte) index},
                item.name.getBytes(StandardCharsets.UTF_8), item.address.getAddress(),
                item.clientBindAddress == null ? new byte[0] : item.clientBindAddress.getAddress());
    }

    public byte[] track(int index, boolean fromClient) throws IOException {
        return mac(key, fromClient ? "client track" : "server track", new byte[]{(byte) index});
    }

    @Override public void close() { Arrays.fill(key, (byte) 0); }
}
