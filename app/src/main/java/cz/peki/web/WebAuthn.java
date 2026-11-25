package cz.peki.web;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import android.nfc.NfcAdapter;
import android.nfc.Tag;
import android.nfc.TagLostException;
import android.nfc.tech.IsoDep;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.util.Base64;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Vlastní WebAuthn pro PekiWeb: stránka (assets/webauthn.js) pošle požadavek, aplikace se domluví
 * s bezpečnostním klíčem přes NFC nebo USB (CTAP2) a vrátí výsledek. Bez Google Play služeb,
 * bez Credential Manageru (ten běžným prohlížečům cizí weby nepustí).
 */
final class WebAuthn {
    interface Reply {
        void send(String json);
    }

    private static final String ACTION_USB_PERMISSION = "cz.peki.web.USB_PERMISSION";

    private final Activity act;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private String polyfill;

    /** Probíhající požadavek (vždy jen jeden). */
    private final class Pending {
        int id;
        String kind;
        JSONObject opt;
        String origin;
        String rpId;
        Reply reply;
        volatile String pin;
        volatile boolean busy;
        volatile boolean done;
        AlertDialog dialog;
        TextView status;
        EditText pinField;
        Ctap.Usb usb;
        final List<String> askedUsb = new ArrayList<>();
    }

    private Pending pending;
    private boolean resumed = true;

    WebAuthn(Activity act) {
        this.act = act;
    }

    /** Skript pro stránky (navigator.credentials → aplikace). */
    String polyfill() {
        if (polyfill == null) {
            try (InputStream in = act.getAssets().open("webauthn.js")) {
                ByteArrayOutputStream b = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
                polyfill = b.toString("UTF-8");
            } catch (IOException e) {
                polyfill = "";
            }
        }
        return polyfill;
    }

    // ------------------------------------------------------------------ zpráva ze stránky (hlavní vlákno)

    void onMessage(String data, String origin, boolean mainFrame, Reply reply) {
        JSONObject msg;
        try {
            msg = new JSONObject(data);
        } catch (Exception e) {
            return;
        }
        int id = msg.optInt("id");
        String kind = msg.optString("kind");
        if ("abort".equals(kind)) {
            if (pending != null && pending.id == id) finish(pending, null);
            return;
        }
        if (origin.endsWith("/")) origin = origin.substring(0, origin.length() - 1);
        android.net.Uri o = android.net.Uri.parse(origin);
        String host = o.getHost();
        boolean secure = "https".equals(o.getScheme()) || "localhost".equals(host);
        if (!mainFrame || !secure || host == null) {
            reply.send(error(id, "NotAllowedError", "Bezpečnostní klíč jde jen na https stránce"));
            return;
        }
        if (pending != null) {
            reply.send(error(id, "NotAllowedError", "Už čeká jiný požadavek"));
            return;
        }
        JSONObject opt = msg.optJSONObject("options");
        if (opt == null || !("create".equals(kind) || "get".equals(kind))) {
            reply.send(error(id, "NotSupportedError", "Neznámý požadavek"));
            return;
        }
        String rpId = "create".equals(kind)
                ? (opt.optJSONObject("rp") != null ? opt.optJSONObject("rp").optString("id", host) : host)
                : opt.optString("rpId", host);
        if (rpId.isEmpty()) rpId = host;
        rpId = rpId.toLowerCase(java.util.Locale.ROOT);
        if (!(host.equals(rpId) || host.endsWith("." + rpId)) || (!rpId.contains(".") && !rpId.equals("localhost"))) {
            reply.send(error(id, "SecurityError", "rpId nepatří ke stránce"));
            return;
        }
        if ("create".equals(kind)) {
            JSONObject sel = opt.optJSONObject("authenticatorSelection");
            if (sel != null && "platform".equals(sel.optString("authenticatorAttachment"))) {
                reply.send(error(id, "NotAllowedError", "Web chce passkey v telefonu, umím jen bezpečnostní klíč"));
                return;
            }
        }
        Pending p = new Pending();
        p.id = id;
        p.kind = kind;
        p.opt = opt;
        p.origin = origin;
        p.rpId = rpId;
        p.reply = reply;
        pending = p;
        showDialog(p);
        startListening();
        long timeout = opt.optLong("timeout", 120000);
        if (timeout < 30000) timeout = 30000;
        if (timeout > 600000) timeout = 600000;
        main.postDelayed(() -> {
            if (pending == p && !p.busy) finish(p, error(p.id, "NotAllowedError", "Vypršel čas"));
        }, timeout);
    }

    void onResume() {
        resumed = true;
        if (pending != null) startListening();
    }

    void onPause() {
        resumed = false;
        stopNfc();
    }

    // ------------------------------------------------------------------ dialog

    private void showDialog(Pending p) {
        LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = Ui.dp(act, 22);
        box.setPadding(pad, Ui.dp(act, 8), pad, 0);
        TextView icon = Ui.text(act, "🔑", 40, Ui.TEXT);
        icon.setGravity(Gravity.CENTER);
        box.addView(icon);
        String what = "create".equals(p.kind) ? "Zaregistrovat bezpečnostní klíč na " : "Přihlásit se bezpečnostním klíčem na ";
        TextView msg = Ui.text(act, what + p.rpId, 16, Ui.TEXT);
        msg.setPadding(0, Ui.dp(act, 8), 0, 0);
        box.addView(msg);
        p.status = Ui.text(act, "Přilož klíč k zadní straně telefonu (NFC), nebo ho připoj přes USB a dotkni se ho.", 14, Ui.TEXT_DIM);
        p.status.setPadding(0, Ui.dp(act, 8), 0, 0);
        box.addView(p.status);
        p.pinField = new EditText(act);
        p.pinField.setHint("PIN klíče");
        p.pinField.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        p.pinField.setTextColor(Ui.TEXT);
        p.pinField.setHintTextColor(Ui.TEXT_DIM);
        p.pinField.setVisibility(View.GONE);
        p.pinField.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence c, int a, int b, int d) { }
            @Override public void onTextChanged(CharSequence c, int a, int b, int d) { }
            @Override public void afterTextChanged(android.text.Editable e) {
                p.pin = e.length() == 0 ? null : e.toString();
            }
        });
        box.addView(p.pinField);
        if (NfcAdapter.getDefaultAdapter(act) == null) {
            p.status.setText("Připoj klíč přes USB a dotkni se ho. (Telefon nemá NFC.)");
        } else if (!NfcAdapter.getDefaultAdapter(act).isEnabled()) {
            p.status.setText("NFC je vypnuté – zapni ho, nebo připoj klíč přes USB.");
        }
        p.dialog = new AlertDialog.Builder(act)
                .setView(box)
                .setNegativeButton("Zrušit", (d, w) -> finish(p, error(p.id, "NotAllowedError", "Zrušeno")))
                .setCancelable(false)
                .show();
    }

    private void status(Pending p, String text, boolean askPin) {
        main.post(() -> {
            if (p.done) return;
            p.status.setText(text);
            if (askPin) {
                p.pinField.setVisibility(View.VISIBLE);
                p.pinField.requestFocus();
            }
        });
    }

    private void finish(Pending p, String replyJson) {
        if (p.done) return;
        p.done = true;
        if (pending == p) pending = null;
        if (p.usb != null) p.usb.cancelled = true;
        stopNfc();
        if (p.dialog != null && p.dialog.isShowing()) {
            try {
                p.dialog.dismiss();
            } catch (Exception ignored) {
            }
        }
        if (replyJson != null) p.reply.send(replyJson);
    }

    // ------------------------------------------------------------------ NFC a USB

    private void startListening() {
        if (!resumed || pending == null) return;
        NfcAdapter nfc = NfcAdapter.getDefaultAdapter(act);
        if (nfc != null && nfc.isEnabled()) {
            nfc.enableReaderMode(act, this::onTag,
                    NfcAdapter.FLAG_READER_NFC_A | NfcAdapter.FLAG_READER_NFC_B | NfcAdapter.FLAG_READER_SKIP_NDEF_CHECK, null);
        }
        pollUsb();
    }

    private void stopNfc() {
        NfcAdapter nfc = NfcAdapter.getDefaultAdapter(act);
        if (nfc != null) {
            try {
                nfc.disableReaderMode(act);
            } catch (Exception ignored) {
            }
        }
    }

    /** NFC: běží na vlákně čtečky. */
    private void onTag(Tag tag) {
        Pending p = pending;
        if (p == null || p.busy) return;
        IsoDep iso = IsoDep.get(tag);
        if (iso == null) {
            status(p, "Tohle není bezpečnostní klíč.", false);
            return;
        }
        p.busy = true;
        status(p, "Komunikuji s klíčem… nech ho přiložený.", false);
        try {
            Ctap ctap = new Ctap(new Ctap.Nfc(iso));
            run(p, ctap);
        } catch (TagLostException e) {
            status(p, "Klíč se vzdálil – přilož ho znovu a podrž.", false);
        } catch (IOException e) {
            status(p, "Klíč neodpověděl: " + e.getMessage(), false);
        } finally {
            p.busy = false;
            try {
                iso.close();
            } catch (IOException ignored) {
            }
        }
    }

    /** USB: každou chvíli se podívá, jestli je připojený klíč (HID). */
    private void pollUsb() {
        Pending p = pending;
        if (p == null || p.done || !resumed) return;
        UsbManager um = (UsbManager) act.getSystemService(Context.USB_SERVICE);
        if (um != null && !p.busy) {
            for (UsbDevice dev : um.getDeviceList().values()) {
                UsbInterface intf = hidInterface(dev);
                if (intf == null) continue;
                if (!um.hasPermission(dev)) {
                    if (!p.askedUsb.contains(dev.getDeviceName())) {
                        p.askedUsb.add(dev.getDeviceName());
                        requestUsbPermission(um, dev);
                    }
                    continue;
                }
                startUsb(p, um, dev, intf);
                break;
            }
        }
        main.postDelayed(this::pollUsb, 800);
    }

    private static UsbInterface hidInterface(UsbDevice dev) {
        for (int i = 0; i < dev.getInterfaceCount(); i++) {
            UsbInterface intf = dev.getInterface(i);
            if (intf.getInterfaceClass() != UsbConstants.USB_CLASS_HID) continue;
            boolean in = false, out = false;
            for (int e = 0; e < intf.getEndpointCount(); e++) {
                UsbEndpoint ep = intf.getEndpoint(e);
                if (ep.getType() != UsbConstants.USB_ENDPOINT_XFER_INT) continue;
                if (ep.getDirection() == UsbConstants.USB_DIR_IN) in = true;
                else out = true;
            }
            if (in && out) return intf;
        }
        return null;
    }

    private void requestUsbPermission(UsbManager um, UsbDevice dev) {
        Intent i = new Intent(ACTION_USB_PERMISSION).setPackage(act.getPackageName());
        int flags = Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0;
        PendingIntent pi = PendingIntent.getBroadcast(act, 0, i, flags);
        BroadcastReceiver r = new BroadcastReceiver() {
            @Override
            public void onReceive(Context c, Intent intent) {
                try {
                    act.unregisterReceiver(this);
                } catch (Exception ignored) {
                }
                pollUsb();
            }
        };
        if (Build.VERSION.SDK_INT >= 33) act.registerReceiver(r, new IntentFilter(ACTION_USB_PERMISSION), Context.RECEIVER_NOT_EXPORTED);
        else act.registerReceiver(r, new IntentFilter(ACTION_USB_PERMISSION));
        um.requestPermission(dev, pi);
    }

    private void startUsb(Pending p, UsbManager um, UsbDevice dev, UsbInterface intf) {
        p.busy = true;
        worker.execute(() -> {
            UsbDeviceConnection conn = um.openDevice(dev);
            if (conn == null) {
                p.busy = false;
                return;
            }
            try {
                conn.claimInterface(intf, true);
                UsbEndpoint in = null, out = null;
                for (int e = 0; e < intf.getEndpointCount(); e++) {
                    UsbEndpoint ep = intf.getEndpoint(e);
                    if (ep.getType() != UsbConstants.USB_ENDPOINT_XFER_INT) continue;
                    if (ep.getDirection() == UsbConstants.USB_DIR_IN) in = ep;
                    else out = ep;
                }
                Ctap.Usb usb = new Ctap.Usb(conn, in, out);
                p.usb = usb;
                status(p, "Dotkni se klíče (bliká).", false);
                run(p, new Ctap(usb));
            } catch (IOException e) {
                status(p, "Klíč přes USB neodpověděl: " + e.getMessage(), false);
                sleepQuiet(1500);
            } finally {
                try {
                    conn.releaseInterface(intf);
                } catch (Exception ignored) {
                }
                conn.close();
                p.usb = null;
                p.busy = false;
            }
        });
    }

    // ------------------------------------------------------------------ samotná operace (vlákno klíče)

    /** Signál, že je potřeba PIN (a klíč přiložit znovu). */
    private static final class NeedPin extends Exception {
        NeedPin(String msg) {
            super(msg);
        }
    }

    private void run(Pending p, Ctap ctap) throws IOException {
        if (p.done) return;
        try {
            JSONObject result = "create".equals(p.kind) ? makeCredential(p, ctap) : getAssertion(p, ctap);
            result.put("credentialId", result.remove("credId"));
            result.put("id", p.id);          // číslo požadavku na straně stránky
            String finalJson = result.toString();
            main.post(() -> finish(p, finalJson));
        } catch (NeedPin e) {
            status(p, e.getMessage(), true);
        } catch (Ctap.CtapException e) {
            String[] err = describe(e.code);
            if (err == null) {
                status(p, "Klíč odmítl požadavek (kód 0x" + Integer.toHexString(e.code) + "). Zkus to znovu.", false);
                return;
            }
            if (e.code == Ctap.ERR_PIN_INVALID) {
                main.post(() -> p.pinField.setText(""));
                p.pin = null;
                status(p, err[1], true);
                return;
            }
            main.post(() -> {
                Toast.makeText(act, err[1], Toast.LENGTH_LONG).show();
                finish(p, error(p.id, err[0], err[1]));
            });
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            main.post(() -> finish(p, error(p.id, "NotAllowedError", "Chyba: " + e.getMessage())));
        }
    }

    private static String[] describe(int code) {
        switch (code) {
            case Ctap.ERR_CREDENTIAL_EXCLUDED:
                return new String[]{"InvalidStateError", "Tenhle klíč už je na webu zaregistrovaný."};
            case Ctap.ERR_NO_CREDENTIALS:
                return new String[]{"NotAllowedError", "Na tomhle klíči není účet pro tenhle web."};
            case Ctap.ERR_UNSUPPORTED_ALGORITHM:
                return new String[]{"NotSupportedError", "Klíč nepodporuje šifrování, které web chce."};
            case Ctap.ERR_OPERATION_DENIED:
            case Ctap.ERR_USER_ACTION_TIMEOUT:
            case Ctap.ERR_ACTION_TIMEOUT:
            case Ctap.ERR_KEEPALIVE_CANCEL:
                return new String[]{"NotAllowedError", "Ověření na klíči neproběhlo."};
            case Ctap.ERR_PIN_INVALID:
                return new String[]{"NotAllowedError", "Špatný PIN – zkus ho znovu a přilož klíč."};
            case Ctap.ERR_PIN_BLOCKED:
                return new String[]{"NotAllowedError", "PIN klíče je zablokovaný."};
            case Ctap.ERR_PIN_AUTH_BLOCKED:
                return new String[]{"NotAllowedError", "Moc pokusů o PIN – odpoj klíč a zkus to znovu."};
            case Ctap.ERR_PIN_NOT_SET:
                return new String[]{"NotAllowedError", "Web chce ověření PINem, ale klíč žádný PIN nemá."};
            case Ctap.ERR_UV_BLOCKED:
                return new String[]{"NotAllowedError", "Ověření otiskem na klíči je zablokované."};
            default:
                return null;
        }
    }

    /** Rozhodne, jestli a jak ověřit uživatele (PIN / vestavěné ověření klíče). */
    private byte[] userVerification(Pending p, Ctap ctap, Ctap.Info info, boolean pinNeededByKey, byte[] hash,
                                    Map<String, Boolean> options) throws Exception {
        String uv = "preferred";
        if ("create".equals(p.kind)) {
            JSONObject sel = p.opt.optJSONObject("authenticatorSelection");
            if (sel != null) uv = sel.optString("userVerification", "preferred");
        } else {
            uv = p.opt.optString("userVerification", "preferred");
        }
        boolean required = "required".equals(uv) || pinNeededByKey;
        boolean preferred = "preferred".equals(uv);
        boolean hasPin = info.option("clientPin");
        boolean builtinUv = info.option("uv");
        if (!required && !(preferred && p.pin != null && hasPin)) return null;
        if (builtinUv && p.pin == null) {
            options.put("uv", true);
            return null;
        }
        if (hasPin) {
            if (p.pin == null) throw new NeedPin("Web chce ověření – zadej PIN klíče a přilož klíč znovu.");
            byte[] token = ctap.pinToken(p.pin);
            return Ctap.pinAuth(token, hash);
        }
        if (required) {
            if (info.hasOption("clientPin")) throw new Ctap.CtapException(Ctap.ERR_PIN_NOT_SET);
            throw new Ctap.CtapException(Ctap.ERR_OPERATION_DENIED);
        }
        return null;
    }

    private JSONObject makeCredential(Pending p, Ctap ctap) throws Exception {
        JSONObject o = p.opt;
        byte[] challenge = buf(o.opt("challenge"));
        if (challenge == null) throw new IOException("chybí challenge");
        String clientData = clientData("webauthn.create", challenge, p.origin);
        byte[] hash = Ctap.sha256(clientData.getBytes(StandardCharsets.UTF_8));
        Ctap.Info info = ctap.getInfo();

        JSONObject rpJ = o.optJSONObject("rp");
        Map<Object, Object> rp = new LinkedHashMap<>();
        rp.put("id", p.rpId);
        if (rpJ != null && rpJ.has("name")) rp.put("name", rpJ.optString("name"));
        JSONObject userJ = o.optJSONObject("user");
        Map<Object, Object> user = new LinkedHashMap<>();
        user.put("id", buf(userJ != null ? userJ.opt("id") : null));
        if (userJ != null && userJ.has("name")) user.put("name", userJ.optString("name"));
        if (userJ != null && userJ.has("displayName")) user.put("displayName", userJ.optString("displayName"));
        if (user.get("id") == null) throw new IOException("chybí user.id");

        List<Object> algs = new ArrayList<>();
        JSONArray params = o.optJSONArray("pubKeyCredParams");
        if (params != null) for (int i = 0; i < params.length(); i++) {
            JSONObject a = params.optJSONObject(i);
            if (a == null || !"public-key".equals(a.optString("type", "public-key"))) continue;
            Map<Object, Object> m = new LinkedHashMap<>();
            m.put("alg", (long) a.optInt("alg"));
            m.put("type", "public-key");
            algs.add(m);
        }
        if (algs.isEmpty()) {
            for (long alg : new long[]{-7, -257}) {
                Map<Object, Object> m = new LinkedHashMap<>();
                m.put("alg", alg);
                m.put("type", "public-key");
                algs.add(m);
            }
        }

        Map<String, Boolean> options = new LinkedHashMap<>();
        JSONObject sel = o.optJSONObject("authenticatorSelection");
        boolean rk = sel != null && ("required".equals(sel.optString("residentKey"))
                || sel.optBoolean("requireResidentKey") || ("preferred".equals(sel.optString("residentKey")) && info.option("rk")));
        if (rk) options.put("rk", true);

        // CTAP 2.1: s nastaveným PINem chce klíč ověření i při registraci (pokud nemá makeCredUvNotRqd)
        boolean keyWantsPin = info.option("clientPin") && (info.option("alwaysUv")
                || (info.versions.contains("FIDO_2_1") && !info.option("makeCredUvNotRqd")) || rk);
        byte[] pinAuth;
        try {
            pinAuth = userVerification(p, ctap, info, keyWantsPin, hash, options);
        } catch (NeedPin e) {
            throw e;
        }

        Map<Object, Object> req = new LinkedHashMap<>();
        req.put(1L, hash);
        req.put(2L, rp);
        req.put(3L, user);
        req.put(4L, algs);
        List<Object> exclude = credList(o.optJSONArray("excludeCredentials"));
        if (!exclude.isEmpty()) req.put(5L, exclude);
        if (!options.isEmpty()) req.put(7L, sortedOptions(options));
        if (pinAuth != null) {
            req.put(8L, pinAuth);
            req.put(9L, 1L);
        }
        Map<Object, Object> r;
        try {
            r = ctap.call(Ctap.CMD_MAKE_CREDENTIAL, req);
        } catch (Ctap.CtapException e) {
            if (e.code == Ctap.ERR_PIN_REQUIRED && p.pin == null) throw new NeedPin("Klíč chce PIN – zadej ho a přilož klíč znovu.");
            throw e;
        }
        String fmt = String.valueOf(Cbor.get(r, 1));
        byte[] authData = Cbor.bytes(r, 2);
        Object attStmt = Cbor.get(r, 3);
        if (authData == null || authData.length < 55) throw new IOException("Neplatná odpověď klíče");

        // authData: rpIdHash(32) flags(1) signCount(4) aaguid(16) credIdLen(2) credId COSEkey
        int idLen = ((authData[53] & 0xFF) << 8) | (authData[54] & 0xFF);
        byte[] credId = java.util.Arrays.copyOfRange(authData, 55, 55 + idLen);
        int keyOff = 55 + idLen;
        Map<Object, Object> cose = Cbor.map(Cbor.decode(authData, keyOff, authData.length - keyOff));
        long alg = cose != null && Cbor.get(cose, 3) instanceof Long ? (Long) Cbor.get(cose, 3) : -7;

        String attestation = o.optString("attestation", "none");
        Map<Object, Object> att = new LinkedHashMap<>();
        if ("none".equals(attestation) || attStmt == null) {
            att.put("fmt", "none");
            att.put("attStmt", new LinkedHashMap<>());
        } else {
            att.put("fmt", fmt);
            att.put("attStmt", attStmt);
        }
        att.put("authData", authData);

        JSONObject res = new JSONObject();
        res.put("credId", b64(credId));
        res.put("clientDataJSON", b64(clientData.getBytes(StandardCharsets.UTF_8)));
        res.put("attestationObject", b64(Cbor.encode(att)));
        res.put("authenticatorData", b64(authData));
        byte[] spki = spki(cose);
        if (spki != null) res.put("publicKey", b64(spki));
        res.put("publicKeyAlgorithm", alg);
        res.put("transports", new JSONArray().put(ctap.transport()));
        return res;
    }

    private JSONObject getAssertion(Pending p, Ctap ctap) throws Exception {
        JSONObject o = p.opt;
        byte[] challenge = buf(o.opt("challenge"));
        if (challenge == null) throw new IOException("chybí challenge");
        String clientData = clientData("webauthn.get", challenge, p.origin);
        byte[] hash = Ctap.sha256(clientData.getBytes(StandardCharsets.UTF_8));
        Ctap.Info info = ctap.getInfo();
        List<Object> allow = credList(o.optJSONArray("allowCredentials"));
        Map<String, Boolean> options = new LinkedHashMap<>();
        byte[] pinAuth = userVerification(p, ctap, info, false, hash, options);

        String appid = null;
        JSONObject ext = o.optJSONObject("extensions");
        if (ext != null && ext.has("appid")) appid = ext.optString("appid", null);

        Map<Object, Object> r;
        boolean usedAppid = false;
        try {
            r = assertion(ctap, p.rpId, hash, allow, options, pinAuth);
        } catch (Ctap.CtapException e) {
            if (e.code == Ctap.ERR_PIN_REQUIRED && p.pin == null) throw new NeedPin("Klíč chce PIN – zadej ho a přilož klíč znovu.");
            if (e.code != Ctap.ERR_NO_CREDENTIALS || appid == null) throw e;
            // klíč registrovaný ještě přes U2F (rozšíření appid)
            byte[] pinAuth2 = pinAuth;
            r = assertion(ctap, appid, hash, allow, options, pinAuth2);
            usedAppid = true;
        }
        byte[] authData = Cbor.bytes(r, 2);
        byte[] sig = Cbor.bytes(r, 3);
        byte[] credId = null;
        Map<Object, Object> cred = Cbor.map(Cbor.get(r, 1));
        if (cred != null) credId = (byte[]) cred.get("id");
        if (credId == null && allow.size() == 1) credId = (byte[]) Cbor.map(allow.get(0)).get("id");
        if (authData == null || sig == null || credId == null) throw new IOException("Neplatná odpověď klíče");
        Map<Object, Object> user = Cbor.map(Cbor.get(r, 4));

        JSONObject res = new JSONObject();
        res.put("credId", b64(credId));
        res.put("clientDataJSON", b64(clientData.getBytes(StandardCharsets.UTF_8)));
        res.put("authenticatorData", b64(authData));
        res.put("signature", b64(sig));
        if (user != null && user.get("id") instanceof byte[]) res.put("userHandle", b64((byte[]) user.get("id")));
        if (usedAppid) res.put("appid", true);
        return res;
    }

    private static Map<Object, Object> assertion(Ctap ctap, String rpId, byte[] hash, List<Object> allow,
                                                 Map<String, Boolean> options, byte[] pinAuth) throws IOException {
        Map<Object, Object> req = new LinkedHashMap<>();
        req.put(1L, rpId);
        req.put(2L, hash);
        if (!allow.isEmpty()) req.put(3L, allow);
        if (!options.isEmpty()) req.put(5L, sortedOptions(options));
        if (pinAuth != null) {
            req.put(6L, pinAuth);
            req.put(7L, 1L);
        }
        return ctap.call(Ctap.CMD_GET_ASSERTION, req);
    }

    // ------------------------------------------------------------------ pomocníci

    /** Kanonické pořadí textových klíčů CTAP: podle délky, pak abecedně. */
    private static Map<Object, Object> sortedOptions(Map<String, Boolean> o) {
        List<String> keys = new ArrayList<>(o.keySet());
        keys.sort((a, b) -> a.length() != b.length() ? a.length() - b.length() : a.compareTo(b));
        Map<Object, Object> m = new LinkedHashMap<>();
        for (String k : keys) m.put(k, o.get(k));
        return m;
    }

    private static List<Object> credList(JSONArray a) {
        List<Object> out = new ArrayList<>();
        if (a == null) return out;
        for (int i = 0; i < a.length(); i++) {
            JSONObject c = a.optJSONObject(i);
            if (c == null) continue;
            byte[] id = buf(c.opt("id"));
            if (id == null) continue;
            Map<Object, Object> m = new LinkedHashMap<>();
            m.put("id", id);
            m.put("type", "public-key");
            out.add(m);
        }
        return out;
    }

    /** {"$b": base64url} ze stránky → bajty. */
    private static byte[] buf(Object o) {
        if (o instanceof JSONObject && ((JSONObject) o).has("$b")) {
            return Base64.decode(((JSONObject) o).optString("$b"), Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
        }
        if (o instanceof String) {     // někdy weby posílají rovnou base64url řetězec
            try {
                return Base64.decode((String) o, Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
            } catch (Exception e) {
                return null;
            }
        }
        return null;
    }

    private static String b64(byte[] b) {
        return Base64.encodeToString(b, Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
    }

    private static String clientData(String type, byte[] challenge, String origin) {
        return "{\"type\":" + JSONObject.quote(type) + ",\"challenge\":" + JSONObject.quote(b64(challenge))
                + ",\"origin\":" + JSONObject.quote(origin) + ",\"crossOrigin\":false}";
    }

    /** Veřejný klíč COSE → SubjectPublicKeyInfo (DER) pro getPublicKey(). */
    private static byte[] spki(Map<Object, Object> cose) {
        if (cose == null) return null;
        Object kty = Cbor.get(cose, 1);
        byte[] x = Cbor.bytes(cose, -2);
        try {
            if (Long.valueOf(2).equals(kty) && x != null) {             // EC2 P-256
                byte[] y = Cbor.bytes(cose, -3);
                if (y == null || x.length != 32 || y.length != 32) return null;
                byte[] prefix = hex("3059301306072a8648ce3d020106082a8648ce3d030107034200");
                ByteArrayOutputStream b = new ByteArrayOutputStream();
                b.write(prefix);
                b.write(4);
                b.write(x);
                b.write(y);
                return b.toByteArray();
            }
            if (Long.valueOf(1).equals(kty) && x != null && x.length == 32) {   // OKP Ed25519
                ByteArrayOutputStream b = new ByteArrayOutputStream();
                b.write(hex("302a300506032b6570032100"));
                b.write(x);
                return b.toByteArray();
            }
        } catch (IOException ignored) {
        }
        return null;
    }

    private static byte[] hex(String s) {
        byte[] b = new byte[s.length() / 2];
        for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(s.substring(2 * i, 2 * i + 2), 16);
        return b;
    }

    private static String error(int id, String name, String message) {
        try {
            return new JSONObject().put("id", id).put("error", name).put("message", message).toString();
        } catch (Exception e) {
            return "{\"id\":" + id + ",\"error\":\"NotAllowedError\"}";
        }
    }

    private static void sleepQuiet(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
        }
    }
}
