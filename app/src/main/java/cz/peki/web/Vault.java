package cz.peki.web;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.security.keystore.UserNotAuthenticatedException;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Správce hesel PNetu (stejný formát zálohy jako PNet Lite – zálohy jdou přenášet mezi nimi). Hesla jsou jen v telefonu v souboru vault.bin, šifrovaná AES-256-GCM klíčem
 * z úložiště klíčů Androidu (klíč z telefonu nejde vytáhnout). Se zámkem je klíč vázaný na ověření
 * (otisk / obličej / PIN telefonu) a po ověření platí 5 minut. Nic se nikam neposílá.
 */
final class Vault {
    static final class Login {
        String host, user, pass;
        /** Schéma webu (https, výjimečně http); id pro Gecko. */
        String scheme = "https", id;
        long created, used;

        Login(String host, String user, String pass) {
            this.id = java.util.UUID.randomUUID().toString();
            this.host = host;
            this.user = user == null ? "" : user;
            this.pass = pass == null ? "" : pass;
            created = System.currentTimeMillis();
        }
    }

    /** Klíč chce ověření uživatele (otisk / PIN). */
    static final class NeedAuth extends Exception {
    }

    /** Klíč zneplatněný (zrušený zámek obrazovky) – hesla nejdou otevřít. */
    static final class Broken extends Exception {
    }

    private static final String KEY_PLAIN = "pnet_vault";
    private static final String KEY_LOCK = "pnet_vault_lock";
    private static final int AUTH_SECONDS = 300;
    private static final byte[] EXPORT_MAGIC = "PNETPW1\n".getBytes(StandardCharsets.US_ASCII);

    private static Vault instance;
    private final Context ctx;
    private List<Login> cache;      // null = zamčeno / nenačteno
    private static int started;

    static synchronized Vault get(Context c) {
        if (instance == null) instance = new Vault(c.getApplicationContext());
        return instance;
    }

    private Vault(Context c) {
        ctx = c;
    }

    private SharedPreferences prefs() {
        return Prefs.of(ctx);
    }

    private File file() {
        return new File(ctx.getFilesDir(), "vault.bin");
    }

    // ------------------------------------------------------------------ zámek

    /** Zamykat otiskem / zámkem obrazovky? */
    boolean lockOn() {
        return prefs().getBoolean(Prefs.PW_LOCK, false);
    }

    /** Jde zámek zapnout? (Android 9+ a nastavený zámek obrazovky) */
    static boolean lockPossible(Context c) {
        if (Build.VERSION.SDK_INT < 28) return false;
        android.app.KeyguardManager km = (android.app.KeyguardManager) c.getSystemService(Context.KEYGUARD_SERVICE);
        return km != null && km.isDeviceSecure();
    }

    /** Aktivity aplikace na obrazovce – když žádná, hesla se zamknou. */
    static synchronized void onStart(Context c) {
        started++;
    }

    static synchronized void onStop(Context c) {
        if (--started <= 0) {
            started = 0;
            get(c).lock();
        }
    }

    synchronized void lock() {
        if (lockOn()) cache = null;
    }

    synchronized boolean unlocked() {
        return cache != null;
    }

    // ------------------------------------------------------------------ rejstřík webů (bez hesel)

    /** Weby s uloženým přihlášením – nešifrovaný seznam jen kvůli nabídce Vyplnit (bez jmen a hesel). */
    Set<String> hosts() {
        return new HashSet<>(prefs().getStringSet("pw_hosts", Collections.emptySet()));
    }

    /** Má web (nebo jiný web na stejné doméně) uložené přihlášení? */
    boolean hasFor(String host) {
        if (host == null) return false;
        String b = base(host);
        for (String h : hosts()) if (h.equals(host) || base(h).equals(b)) return true;
        return false;
    }

    // ------------------------------------------------------------------ načtení a uložení

    /** Načte hesla (když už nejsou v paměti). Vyhodí NeedAuth, když je potřeba ověření. */
    synchronized List<Login> load() throws Exception {
        if (cache != null) return cache;
        File f = file();
        if (!f.exists()) {
            cache = new ArrayList<>();
            return cache;
        }
        byte[] all = read(new FileInputStream(f));
        if (all.length < 14) throw new java.io.IOException("Poškozený soubor hesel");
        String alias = all[0] == 2 ? KEY_LOCK : KEY_PLAIN;
        SecretKey key = key(alias, false, all[0] == 2);
        if (key == null) throw new Broken();
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        try {
            c.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, Arrays.copyOfRange(all, 1, 13)));
        } catch (UserNotAuthenticatedException e) {
            throw new NeedAuth();
        } catch (android.security.keystore.KeyPermanentlyInvalidatedException e) {
            throw new Broken();
        }
        byte[] plain = c.doFinal(all, 13, all.length - 13);
        cache = parse(new String(plain, StandardCharsets.UTF_8));
        return cache;
    }

    /** Zapíše hesla zašifrovaná aktuálním klíčem. */
    private void write(List<Login> list, boolean lock) throws Exception {
        SecretKey key = key(lock ? KEY_LOCK : KEY_PLAIN, true, lock);
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        try {
            c.init(Cipher.ENCRYPT_MODE, key);
        } catch (UserNotAuthenticatedException e) {
            throw new NeedAuth();
        } catch (android.security.keystore.KeyPermanentlyInvalidatedException e) {
            throw new Broken();
        }
        byte[] iv = c.getIV();
        byte[] enc = c.doFinal(json(list).getBytes(StandardCharsets.UTF_8));
        File tmp = new File(ctx.getFilesDir(), "vault.bin.part");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(lock ? 2 : 1);
            out.write(iv);
            out.write(enc);
            out.getFD().sync();
        }
        if (!tmp.renameTo(file())) throw new java.io.IOException("Soubor hesel nejde zapsat");
        HashSet<String> hs = new HashSet<>();
        for (Login l : list) hs.add(l.host);
        prefs().edit().putStringSet("pw_hosts", hs).apply();
    }

    private synchronized void save() throws Exception {
        write(cache, lockOn());
    }

    /** Klíč z úložiště klíčů; create = vytvořit, když chybí. */
    private static SecretKey key(String alias, boolean create, boolean lock) throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        if (ks.containsAlias(alias)) return (SecretKey) ks.getKey(alias, null);
        if (!create) return null;
        KeyGenParameterSpec.Builder b = new KeyGenParameterSpec.Builder(alias,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256);
        if (lock) {
            b.setUserAuthenticationRequired(true);
            if (Build.VERSION.SDK_INT >= 30) {
                b.setUserAuthenticationParameters(AUTH_SECONDS,
                        KeyProperties.AUTH_BIOMETRIC_STRONG | KeyProperties.AUTH_DEVICE_CREDENTIAL);
            } else {
                b.setUserAuthenticationValidityDurationSeconds(AUTH_SECONDS);
            }
        }
        KeyGenerator g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        g.init(b.build());
        return g.generateKey();
    }

    private static void deleteKey(String alias) {
        try {
            KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
            ks.load(null);
            if (ks.containsAlias(alias)) ks.deleteEntry(alias);
        } catch (Exception ignored) {
        }
    }

    /** Zapnout / vypnout zámek: hesla se přešifrují druhým klíčem, starý se smaže. */
    synchronized void setLock(boolean on) throws Exception {
        load();
        if (on) {
            deleteKey(KEY_LOCK);    // nový klíč – platnost ověření začne až po dalším odemčení
        }
        write(cache, on);
        deleteKey(on ? KEY_PLAIN : KEY_LOCK);
        prefs().edit().putBoolean(Prefs.PW_LOCK, on).apply();
    }

    /** Smaže všechna hesla i klíče (po zneplatnění klíče nebo na přání). */
    synchronized void wipe() {
        file().delete();
        deleteKey(KEY_PLAIN);
        deleteKey(KEY_LOCK);
        cache = null;
        prefs().edit().remove("pw_hosts").putBoolean(Prefs.PW_LOCK, false).apply();
    }

    // ------------------------------------------------------------------ práce s hesly (po load())

    /** Přihlášení pro web: nejdřív přesně tenhle web, pak ostatní na stejné doméně. */
    synchronized List<Login> forHost(String host) throws Exception {
        List<Login> exact = new ArrayList<>(), same = new ArrayList<>();
        String b = base(host);
        for (Login l : load()) {
            if (l.host.equals(host)) exact.add(l);
            else if (base(l.host).equals(b)) same.add(l);
        }
        Sort.used(exact);
        Sort.used(same);
        exact.addAll(same);
        return exact;
    }

    /** 0 = beze změny (už uložené), 1 = nové, 2 = změněné heslo. */
    synchronized int put(String host, String user, String pass) throws Exception {
        return put(host, "https", user, pass);
    }

    synchronized int put(String host, String scheme, String user, String pass) throws Exception {
        List<Login> l = load();
        for (Login x : l) {
            if (x.host.equals(host) && x.user.equals(user == null ? "" : user)) {
                if (x.pass.equals(pass)) return 0;
                String old = x.pass;
                x.pass = pass;
                try {
                    save();
                } catch (Exception e) {
                    x.pass = old;
                    throw e;
                }
                return 2;
            }
        }
        Login n = new Login(host, user, pass);
        if (scheme != null && !scheme.isEmpty()) n.scheme = scheme;
        l.add(n);
        try {
            save();
        } catch (Exception e) {
            l.remove(n);
            throw e;
        }
        return 1;
    }

    synchronized void update(Login x, String host, String user, String pass) throws Exception {
        load();
        String[] old = {x.host, x.user, x.pass};
        x.host = host;
        x.user = user;
        x.pass = pass;
        try {
            save();
        } catch (Exception e) {
            x.host = old[0];
            x.user = old[1];
            x.pass = old[2];
            throw e;
        }
    }

    synchronized void remove(Login x) throws Exception {
        load().remove(x);
        save();
    }

    synchronized void used(Login x) {
        x.used = System.currentTimeMillis();
        try {
            save();
        } catch (Exception ignored) {
        }
    }

    /** Přidá přihlášení ze zálohy / CSV (stejný web + jméno přepíše heslem z importu). Vrátí počet nových. */
    synchronized int merge(List<Login> in) throws Exception {
        List<Login> l = load();
        int added = 0;
        List<Login> backup = new ArrayList<>();
        for (Login x : l) {
            Login c = new Login(x.host, x.user, x.pass);
            c.created = x.created;
            c.used = x.used;
            backup.add(c);
        }
        for (Login n : in) {
            if (n.host == null || n.host.isEmpty() || n.pass.isEmpty()) continue;
            boolean found = false;
            for (Login x : l) {
                if (x.host.equals(n.host) && x.user.equals(n.user)) {
                    x.pass = n.pass;
                    found = true;
                    break;
                }
            }
            if (!found) {
                l.add(n);
                added++;
            }
        }
        try {
            save();
        } catch (Exception e) {
            l.clear();
            l.addAll(backup);
            throw e;
        }
        return added;
    }

    // ------------------------------------------------------------------ weby bez ukládání

    Set<String> never() {
        return new HashSet<>(prefs().getStringSet("pw_never", Collections.emptySet()));
    }

    void setNever(String host, boolean on) {
        Set<String> s = never();
        if (on) s.add(host);
        else s.remove(host);
        prefs().edit().putStringSet("pw_never", s).apply();
    }

    // ------------------------------------------------------------------ JSON

    private static String json(List<Login> list) throws Exception {
        JSONArray a = new JSONArray();
        for (Login l : list) {
            JSONObject o = new JSONObject();
            o.put("host", l.host);
            o.put("user", l.user);
            o.put("pass", l.pass);
            o.put("created", l.created);
            o.put("used", l.used);
            o.put("id", l.id);
            if (!"https".equals(l.scheme)) o.put("scheme", l.scheme);
            a.put(o);
        }
        JSONObject root = new JSONObject();
        root.put("v", 1);
        root.put("logins", a);
        return root.toString();
    }

    private static List<Login> parse(String s) throws Exception {
        JSONArray a = new JSONObject(s).getJSONArray("logins");
        List<Login> out = new ArrayList<>();
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.getJSONObject(i);
            Login l = new Login(o.getString("host"), o.optString("user"), o.optString("pass"));
            l.created = o.optLong("created");
            l.used = o.optLong("used");
            String id = o.optString("id");
            if (!id.isEmpty()) l.id = id;
            l.scheme = o.optString("scheme", "https");
            out.add(l);
        }
        return out;
    }

    // ------------------------------------------------------------------ šifrovaná záloha

    /** Záloha zašifrovaná heslem zálohy (PBKDF2-SHA256 + AES-256-GCM). */
    synchronized byte[] export(char[] password) throws Exception {
        byte[] salt = new byte[16];
        new SecureRandom().nextBytes(salt);
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, derive(password, salt));
        byte[] enc = c.doFinal(json(load()).getBytes(StandardCharsets.UTF_8));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(EXPORT_MAGIC);
        out.write(salt);
        out.write(c.getIV());
        out.write(enc);
        return out.toByteArray();
    }

    static boolean isBackup(byte[] data) {
        if (data.length < EXPORT_MAGIC.length + 28) return false;
        for (int i = 0; i < EXPORT_MAGIC.length; i++) if (data[i] != EXPORT_MAGIC[i]) return false;
        return true;
    }

    /** Přečte zálohu; špatné heslo = výjimka. */
    static List<Login> readBackup(byte[] data, char[] password) throws Exception {
        int p = EXPORT_MAGIC.length;
        byte[] salt = Arrays.copyOfRange(data, p, p + 16);
        byte[] iv = Arrays.copyOfRange(data, p + 16, p + 28);
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE, derive(password, salt), new GCMParameterSpec(128, iv));
        byte[] plain = c.doFinal(data, p + 28, data.length - p - 28);
        return parse(new String(plain, StandardCharsets.UTF_8));
    }

    private static SecretKey derive(char[] password, byte[] salt) throws Exception {
        PBEKeySpec spec = new PBEKeySpec(password, salt, 210000, 256);
        byte[] k = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
        spec.clearPassword();
        return new SecretKeySpec(k, "AES");
    }

    // ------------------------------------------------------------------ import CSV (Chrome, Firefox, Proton Pass, Bitwarden …)

    static List<Login> readCsv(String text) {
        List<List<String>> rows = csv(text);
        List<Login> out = new ArrayList<>();
        if (rows.isEmpty()) return out;
        List<String> head = new ArrayList<>();
        for (String h : rows.get(0)) head.add(h.trim().toLowerCase(Locale.ROOT));
        int url = col(head, "url", "login_uri", "website", "origin", "uri", "hostname");
        int user = col(head, "username", "login_username", "user", "login", "email");
        int pass = col(head, "password", "login_password");
        if (url < 0 || pass < 0) return out;
        for (int i = 1; i < rows.size(); i++) {
            List<String> r = rows.get(i);
            if (r.size() <= Math.max(url, pass)) continue;
            String u = r.get(url).trim();
            if (u.isEmpty()) continue;
            if (!u.contains("://")) u = "https://" + u;
            String host = android.net.Uri.parse(u).getHost();
            if (host == null) continue;
            String name = user >= 0 && user < r.size() ? r.get(user) : "";
            // Proton Pass má jméno i e-mail – když jméno chybí, vezme e-mail
            if (name.isEmpty()) {
                int em = head.indexOf("email");
                if (em >= 0 && em < r.size()) name = r.get(em);
            }
            out.add(new Login(host.toLowerCase(Locale.ROOT), name, r.get(pass)));
        }
        return out;
    }

    private static int col(List<String> head, String... names) {
        for (String n : names) {
            int i = head.indexOf(n);
            if (i >= 0) return i;
        }
        return -1;
    }

    private static List<List<String>> csv(String s) {
        List<List<String>> rows = new ArrayList<>();
        List<String> row = new ArrayList<>();
        StringBuilder cell = new StringBuilder();
        boolean q = false;
        if (s.startsWith("﻿")) s = s.substring(1);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (q) {
                if (c == '"') {
                    if (i + 1 < s.length() && s.charAt(i + 1) == '"') {
                        cell.append('"');
                        i++;
                    } else q = false;
                } else cell.append(c);
            } else if (c == '"') q = true;
            else if (c == ',') {
                row.add(cell.toString());
                cell.setLength(0);
            } else if (c == '\n' || c == '\r') {
                if (c == '\r' && i + 1 < s.length() && s.charAt(i + 1) == '\n') i++;
                row.add(cell.toString());
                cell.setLength(0);
                if (!(row.size() == 1 && row.get(0).isEmpty())) rows.add(row);
                row = new ArrayList<>();
            } else cell.append(c);
        }
        if (cell.length() > 0 || !row.isEmpty()) {
            row.add(cell.toString());
            rows.add(row);
        }
        return rows;
    }

    static byte[] read(InputStream in) throws Exception {
        try (InputStream i = in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = i.read(buf)) > 0) out.write(buf, 0, n);
            return out.toByteArray();
        }
    }

    /** Přihlášení pro doménu od Gecka (eTLD+1): ta doména a všechny její subdomény. */
    synchronized List<Login> forDomain(String domain) throws Exception {
        List<Login> out = new ArrayList<>();
        if (domain == null) return out;
        String d = domain.toLowerCase(Locale.ROOT);
        for (Login l : load()) {
            if (l.host.equals(d) || l.host.endsWith("." + d)) out.add(l);
        }
        Sort.used(out);
        return out;
    }

    /** Má doména od Gecka (nebo její subdoména) uložené přihlášení? Bez odemčení. */
    boolean hasForDomain(String domain) {
        if (domain == null) return false;
        String d = domain.toLowerCase(Locale.ROOT);
        for (String h : hosts()) if (h.equals(d) || h.endsWith("." + d)) return true;
        return false;
    }

    synchronized Login byId(String id) throws Exception {
        if (id == null) return null;
        for (Login l : load()) if (id.equals(l.id)) return l;
        return null;
    }

    /** Přibližná registrovatelná doména (eTLD+1). */
    static String base(String host) {
        if (host == null) return "";
        String[] p = host.split("\\.");
        if (p.length <= 2) return host;
        String sld = p[p.length - 2];
        boolean two = p[p.length - 1].length() == 2 && Arrays.asList("co", "com", "org", "net", "gov", "ac", "edu", "or", "ne").contains(sld);
        int n = two ? 3 : 2;
        StringBuilder b = new StringBuilder();
        for (int i = p.length - n; i < p.length; i++) {
            if (b.length() > 0) b.append('.');
            b.append(p[i]);
        }
        return b.toString();
    }

    /** Řazení: naposledy použité nahoře. */
    private static final class Sort {
        static void used(List<Login> l) {
            Collections.sort(l, (a, b) -> Long.compare(Math.max(b.used, b.created), Math.max(a.used, a.created)));
        }
    }
}
