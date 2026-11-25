package cz.peki.web;

import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.nfc.tech.IsoDep;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECPoint;
import java.security.spec.ECPublicKeySpec;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.Mac;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * CTAP2 (FIDO2) – komunikace s bezpečnostním klíčem přes NFC nebo USB, bez Google Play služeb.
 * Umí authenticatorGetInfo, MakeCredential, GetAssertion a PIN protokol 1.
 */
final class Ctap {
    static final int CMD_MAKE_CREDENTIAL = 0x01, CMD_GET_ASSERTION = 0x02, CMD_GET_INFO = 0x04, CMD_CLIENT_PIN = 0x06;

    // chybové kódy CTAP2
    static final int ERR_CREDENTIAL_EXCLUDED = 0x19, ERR_UNSUPPORTED_ALGORITHM = 0x26, ERR_OPERATION_DENIED = 0x27,
            ERR_NO_CREDENTIALS = 0x2E, ERR_USER_ACTION_TIMEOUT = 0x2F, ERR_PIN_INVALID = 0x31, ERR_PIN_BLOCKED = 0x32,
            ERR_PIN_AUTH_INVALID = 0x33, ERR_PIN_AUTH_BLOCKED = 0x34, ERR_PIN_NOT_SET = 0x35, ERR_PIN_REQUIRED = 0x36,
            ERR_UV_BLOCKED = 0x3C, ERR_KEEPALIVE_CANCEL = 0x2D, ERR_ACTION_TIMEOUT = 0x3A;

    static final class CtapException extends IOException {
        final int code;

        CtapException(int code) {
            super("CTAP2 chyba 0x" + Integer.toHexString(code));
            this.code = code;
        }
    }

    /** Přenos jedné CTAP2 zprávy (příkaz + CBOR) a vrácení odpovědi (stavový bajt + CBOR). */
    interface Transport {
        byte[] cbor(byte[] request) throws IOException;

        String name();      // „nfc“ / „usb“ pro getTransports()
    }

    private final Transport t;

    Ctap(Transport t) {
        this.t = t;
    }

    String transport() {
        return t.name();
    }

    /** Pošle příkaz, zkontroluje stav a vrátí dekódovanou CBOR mapu (nebo null). */
    Map<Object, Object> call(int cmd, Map<Object, Object> params) throws IOException {
        byte[] body = params == null ? new byte[0] : Cbor.encode(params);
        byte[] req = new byte[body.length + 1];
        req[0] = (byte) cmd;
        System.arraycopy(body, 0, req, 1, body.length);
        byte[] resp = t.cbor(req);
        if (resp.length == 0) throw new IOException("Prázdná odpověď klíče");
        int status = resp[0] & 0xFF;
        if (status != 0) throw new CtapException(status);
        if (resp.length == 1) return null;
        return Cbor.map(Cbor.decode(resp, 1, resp.length - 1));
    }

    // ------------------------------------------------------------------ getInfo

    static final class Info {
        final List<String> versions = new ArrayList<>();
        final Map<String, Boolean> options = new LinkedHashMap<>();
        final List<Long> pinProtocols = new ArrayList<>();

        boolean option(String name) {
            Boolean b = options.get(name);
            return b != null && b;
        }

        boolean hasOption(String name) {
            return options.containsKey(name);
        }
    }

    Info getInfo() throws IOException {
        Map<Object, Object> m = call(CMD_GET_INFO, null);
        Info info = new Info();
        Object v = Cbor.get(m, 1);
        if (v instanceof List) for (Object o : (List<?>) v) info.versions.add(String.valueOf(o));
        Map<Object, Object> opts = Cbor.map(Cbor.get(m, 4));
        if (opts != null) for (Map.Entry<Object, Object> e : opts.entrySet()) {
            if (e.getValue() instanceof Boolean) info.options.put(String.valueOf(e.getKey()), (Boolean) e.getValue());
        }
        Object p = Cbor.get(m, 6);
        if (p instanceof List) for (Object o : (List<?>) p) if (o instanceof Long) info.pinProtocols.add((Long) o);
        return info;
    }

    // ------------------------------------------------------------------ PIN protokol 1

    /** Z PINu získá pinToken (pinUvAuthToken) – pro výpočet pinAuth. */
    byte[] pinToken(String pin) throws Exception {
        // 1) klíč klíče pro dohodu (ECDH P-256)
        Map<Object, Object> req = new LinkedHashMap<>();
        req.put(1L, 1L);    // pinProtocol
        req.put(2L, 2L);    // getKeyAgreement
        Map<Object, Object> r = call(CMD_CLIENT_PIN, req);
        Map<Object, Object> cose = Cbor.map(Cbor.get(r, 1));
        byte[] ax = Cbor.bytes(cose, -2), ay = Cbor.bytes(cose, -3);
        if (ax == null || ay == null) throw new IOException("Klíč neposlal klíč pro dohodu");

        KeyPairGenerator kpg = KeyPairGenerator.getInstance("EC");
        kpg.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair kp = kpg.generateKeyPair();
        ECPublicKey mine = (ECPublicKey) kp.getPublic();
        ECPublicKeySpec spec = new ECPublicKeySpec(new ECPoint(new BigInteger(1, ax), new BigInteger(1, ay)), mine.getParams());
        java.security.PublicKey theirs = KeyFactory.getInstance("EC").generatePublic(spec);
        KeyAgreement ka = KeyAgreement.getInstance("ECDH");
        ka.init(kp.getPrivate());
        ka.doPhase(theirs, true);
        byte[] shared = sha256(ka.generateSecret());     // SHA-256(Z.x)

        // 2) pinHashEnc = AES-256-CBC(shared, IV=0, LEFT(SHA-256(PIN), 16))
        byte[] pinHash = Arrays.copyOf(sha256(pin.getBytes(StandardCharsets.UTF_8)), 16);
        byte[] pinHashEnc = aes(shared, pinHash, true);

        Map<Object, Object> platformKey = new LinkedHashMap<>();
        platformKey.put(1L, 2L);       // kty: EC2
        platformKey.put(3L, -25L);     // alg: ECDH-ES+HKDF-256
        platformKey.put(-1L, 1L);      // crv: P-256
        platformKey.put(-2L, fixed32(mine.getW().getAffineX()));
        platformKey.put(-3L, fixed32(mine.getW().getAffineY()));

        Map<Object, Object> req2 = new LinkedHashMap<>();
        req2.put(1L, 1L);
        req2.put(2L, 5L);             // getPinToken
        req2.put(3L, platformKey);
        req2.put(6L, pinHashEnc);
        Map<Object, Object> r2 = call(CMD_CLIENT_PIN, req2);
        byte[] tokenEnc = Cbor.bytes(r2, 2);
        if (tokenEnc == null) throw new IOException("Klíč nevrátil token");
        return aes(shared, tokenEnc, false);
    }

    static byte[] pinAuth(byte[] pinToken, byte[] clientDataHash) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(pinToken, "HmacSHA256"));
        return Arrays.copyOf(mac.doFinal(clientDataHash), 16);
    }

    private static byte[] aes(byte[] key, byte[] data, boolean encrypt) throws Exception {
        Cipher c = Cipher.getInstance("AES/CBC/NoPadding");
        c.init(encrypt ? Cipher.ENCRYPT_MODE : Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(new byte[16]));
        return c.doFinal(data);
    }

    static byte[] sha256(byte[] b) throws Exception {
        return MessageDigest.getInstance("SHA-256").digest(b);
    }

    private static byte[] fixed32(BigInteger v) {
        byte[] b = v.toByteArray();
        byte[] out = new byte[32];
        if (b.length >= 32) System.arraycopy(b, b.length - 32, out, 0, 32);
        else System.arraycopy(b, 0, out, 32 - b.length, b.length);
        return out;
    }

    // ================================================================== NFC

    /** Klíč přiložený přes NFC (ISO 7816 APDU, aplet FIDO). */
    static final class Nfc implements Transport {
        private static final byte[] SELECT_FIDO = {0x00, (byte) 0xA4, 0x04, 0x00, 0x08,
                (byte) 0xA0, 0x00, 0x00, 0x06, 0x47, 0x2F, 0x00, 0x01, 0x00};
        private final IsoDep iso;

        Nfc(IsoDep iso) throws IOException {
            this.iso = iso;
            iso.connect();
            iso.setTimeout(30000);
            byte[] r = transceive(SELECT_FIDO);
            if (sw(r) != 0x9000) throw new IOException("Tohle není bezpečnostní klíč FIDO");
        }

        @Override
        public String name() {
            return "nfc";
        }

        @Override
        public byte[] cbor(byte[] request) throws IOException {
            byte[] r;
            if (request.length <= 255) {
                r = transceive(apdu(0x80, 0x10, request, false));
            } else if (iso.isExtendedLengthApduSupported()) {
                r = transceive(apdu(0x80, 0x10, request, true));
            } else {
                // řetězení krátkých APDU (CLA 0x90)
                int off = 0;
                r = null;
                while (off < request.length) {
                    int n = Math.min(255, request.length - off);
                    boolean last = off + n >= request.length;
                    byte[] part = Arrays.copyOfRange(request, off, off + n);
                    r = transceive(apdu(last ? 0x80 : 0x90, 0x10, part, false));
                    if (!last && sw(r) != 0x9000) throw new IOException("NFC: chyba při řetězení");
                    off += n;
                }
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            while (true) {
                int sw = sw(r);
                if (sw == 0x9100) {
                    // klíč ještě pracuje (čeká na dotyk) – zeptat se znovu
                    sleep(100);
                    r = transceive(new byte[]{(byte) 0x80, 0x11, 0x00, 0x00, 0x00});
                    continue;
                }
                out.write(r, 0, r.length - 2);
                if ((sw >> 8) == 0x61) {
                    r = transceive(new byte[]{0x00, (byte) 0xC0, 0x00, 0x00, (byte) (sw & 0xFF)});
                    continue;
                }
                if (sw != 0x9000) throw new IOException("NFC: stav " + Integer.toHexString(sw));
                return out.toByteArray();
            }
        }

        private static byte[] apdu(int cla, int ins, byte[] data, boolean extended) {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            b.write(cla);
            b.write(ins);
            b.write(0);
            b.write(0);
            if (extended) {
                b.write(0);
                b.write(data.length >> 8);
                b.write(data.length);
                b.write(data, 0, data.length);
                b.write(0);
                b.write(0);
            } else {
                b.write(data.length);
                b.write(data, 0, data.length);
                b.write(0);
            }
            return b.toByteArray();
        }

        private byte[] transceive(byte[] apdu) throws IOException {
            byte[] r = iso.transceive(apdu);
            if (r == null || r.length < 2) throw new IOException("NFC: krátká odpověď");
            return r;
        }

        private static int sw(byte[] r) {
            return ((r[r.length - 2] & 0xFF) << 8) | (r[r.length - 1] & 0xFF);
        }
    }

    // ================================================================== USB (CTAPHID)

    /** Klíč připojený přes USB – rámce CTAPHID po 64 bajtech. */
    static final class Usb implements Transport {
        private static final int PACKET = 64;
        private static final int CMD_INIT = 0x86, CMD_CBOR = 0x90, CMD_KEEPALIVE = 0xBB, CMD_ERROR = 0xBF;
        private final UsbDeviceConnection conn;
        private final UsbEndpoint in, out;
        private byte[] cid = {(byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF};
        volatile boolean cancelled;

        Usb(UsbDeviceConnection conn, UsbEndpoint in, UsbEndpoint out) throws IOException {
            this.conn = conn;
            this.in = in;
            this.out = out;
            byte[] nonce = new byte[8];
            new SecureRandom().nextBytes(nonce);
            byte[] r = transact(CMD_INIT, nonce, 3000);
            if (r.length < 12 || !Arrays.equals(Arrays.copyOf(r, 8), nonce)) throw new IOException("USB: klíč neodpověděl");
            cid = Arrays.copyOfRange(r, 8, 12);
        }

        @Override
        public String name() {
            return "usb";
        }

        @Override
        public byte[] cbor(byte[] request) throws IOException {
            return transact(CMD_CBOR, request, 60000);
        }

        private byte[] transact(int cmd, byte[] data, int timeoutMs) throws IOException {
            // odeslání
            int off = 0;
            int seq = 0;
            byte[] p = new byte[PACKET];
            System.arraycopy(cid, 0, p, 0, 4);
            p[4] = (byte) cmd;
            p[5] = (byte) (data.length >> 8);
            p[6] = (byte) data.length;
            int n = Math.min(PACKET - 7, data.length);
            System.arraycopy(data, 0, p, 7, n);
            send(p);
            off = n;
            while (off < data.length) {
                p = new byte[PACKET];
                System.arraycopy(cid, 0, p, 0, 4);
                p[4] = (byte) seq++;
                n = Math.min(PACKET - 5, data.length - off);
                System.arraycopy(data, off, p, 5, n);
                send(p);
                off += n;
            }
            // příjem (KEEPALIVE = klíč čeká na dotyk)
            long deadline = System.currentTimeMillis() + timeoutMs;
            byte[] first;
            while (true) {
                if (cancelled) throw new CtapException(ERR_KEEPALIVE_CANCEL);
                first = recv(deadline);
                if (!Arrays.equals(Arrays.copyOf(first, 4), cid) && cmd != CMD_INIT) continue;
                int c = first[4] & 0xFF;
                if (c == CMD_KEEPALIVE) continue;
                if (c == CMD_ERROR) throw new IOException("USB: chyba CTAPHID " + (first[7] & 0xFF));
                if (cmd == CMD_INIT && !Arrays.equals(Arrays.copyOf(first, 4), cid)) continue;
                break;
            }
            int len = ((first[5] & 0xFF) << 8) | (first[6] & 0xFF);
            ByteArrayOutputStream res = new ByteArrayOutputStream();
            res.write(first, 7, Math.min(len, PACKET - 7));
            while (res.size() < len) {
                byte[] cont = recv(deadline);
                if (!Arrays.equals(Arrays.copyOf(cont, 4), cid)) continue;
                res.write(cont, 5, Math.min(len - res.size(), PACKET - 5));
            }
            return res.toByteArray();
        }

        private void send(byte[] p) throws IOException {
            if (conn.bulkTransfer(out, p, p.length, 2000) < 0) throw new IOException("USB: zápis selhal");
        }

        private byte[] recv(long deadline) throws IOException {
            byte[] p = new byte[PACKET];
            while (System.currentTimeMillis() < deadline) {
                if (cancelled) throw new CtapException(ERR_KEEPALIVE_CANCEL);
                int r = conn.bulkTransfer(in, p, p.length, 500);
                if (r > 0) return p;
            }
            throw new CtapException(ERR_USER_ACTION_TIMEOUT);
        }
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
        }
    }
}
