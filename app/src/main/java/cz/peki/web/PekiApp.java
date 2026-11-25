package cz.peki.web;

import android.app.Application;

import java.io.File;
import java.io.FileOutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;

/**
 * Zachytí pád aplikace a uloží výpis do soukromé složky (files/crash.txt) – nikam se neposílá.
 * Při dalším spuštění ho prohlížeč ukáže, ať jde zkopírovat.
 */
public class PekiApp extends Application {
    static final String CRASH_FILE = "crash.txt";

    @Override
    public void onCreate() {
        super.onCreate();
        Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, e) -> {
            try {
                StringWriter sw = new StringWriter();
                e.printStackTrace(new PrintWriter(sw));
                String trace = sw.toString();
                String version = "";
                try {
                    version = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
                } catch (Exception ignored) {
                }
                String text = "PekiWeb " + version + " · Android " + android.os.Build.VERSION.RELEASE
                        + " · " + android.os.Build.MODEL + "\nvlákno: " + thread.getName() + "\n\n" + trace;
                try (FileOutputStream out = new FileOutputStream(new File(getFilesDir(), CRASH_FILE))) {
                    out.write(text.getBytes(StandardCharsets.UTF_8));
                }
                // pád při ověření klíčem: příště WebAuthn rovnou vypnout, ať se to neopakuje
                String low = trace.toLowerCase();
                if (low.contains("webauthn") || low.contains("credential") || low.contains("fido")) {
                    Prefs.of(this).edit().putBoolean(Prefs.WEBAUTHN, false).commit();
                }
            } catch (Throwable ignored) {
            }
            if (prev != null) prev.uncaughtException(thread, e);
        });
    }
}
