package cz.peki.lite;

import android.app.Activity;
import android.app.AlertDialog;
import android.hardware.biometrics.BiometricPrompt;
import android.os.Build;
import android.os.CancellationSignal;
import android.widget.Toast;

/**
 * Odemčení hesel otiskem / obličejem / PINem telefonu (systémové okno BiometricPrompt).
 * Úkol, který potřebuje klíč s ověřením, se po odemčení zopakuje.
 */
final class Auth {
    private Auth() {
    }

    /** Právě běží systémové ověření (PIN může být samostatná obrazovka – aktivita se mezitím zastaví). */
    static boolean active;

    interface Task {
        void run() throws Exception;
    }

    /** Spustí úkol; když chce klíč ověření, zeptá se a zkusí to znovu. fail = zrušeno nebo chyba. */
    static void run(Activity a, String why, Task task, Runnable fail) {
        try {
            task.run();
        } catch (Vault.NeedAuth e) {
            prompt(a, why, () -> {
                try {
                    task.run();
                } catch (Exception x) {
                    error(a, x);
                    if (fail != null) fail.run();
                }
            }, fail);
        } catch (Exception e) {
            error(a, e);
            if (fail != null) fail.run();
        }
    }

    /** Systémové ověření; ok jen po úspěchu. */
    static void prompt(Activity a, String why, Runnable ok, Runnable fail) {
        if (Build.VERSION.SDK_INT < 28) {
            if (fail != null) fail.run();
            return;
        }
        BiometricPrompt.Builder b = new BiometricPrompt.Builder(a)
                .setTitle("Hesla v PNet Lite")
                .setSubtitle(why);
        if (Build.VERSION.SDK_INT >= 30) {
            b.setAllowedAuthenticators(android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_STRONG
                    | android.hardware.biometrics.BiometricManager.Authenticators.DEVICE_CREDENTIAL);
        } else if (Build.VERSION.SDK_INT >= 29) {
            b.setDeviceCredentialAllowed(true);
        } else {
            b.setNegativeButton("Zrušit", a.getMainExecutor(), (d, w) -> {
                active = false;
                if (fail != null) fail.run();
            });
        }
        active = true;
        try {
            b.build().authenticate(new CancellationSignal(), a.getMainExecutor(), new BiometricPrompt.AuthenticationCallback() {
                @Override
                public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult result) {
                    active = false;
                    ok.run();
                }

                @Override
                public void onAuthenticationError(int code, CharSequence msg) {
                    active = false;
                    if (code != BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED && code != BiometricPrompt.BIOMETRIC_ERROR_CANCELED
                            && code != BiometricPrompt.BIOMETRIC_ERROR_NEGATIVE_BUTTON && msg != null) {
                        Toast.makeText(a, msg, Toast.LENGTH_SHORT).show();
                    }
                    if (fail != null) fail.run();
                }
            });
        } catch (Exception e) {
            active = false;
            Toast.makeText(a, "Ověření nejde spustit: " + e.getMessage(), Toast.LENGTH_LONG).show();
            if (fail != null) fail.run();
        }
    }

    static void error(Activity a, Exception e) {
        if (e instanceof Vault.Broken) {
            new AlertDialog.Builder(a)
                    .setTitle("Hesla nejdou otevřít")
                    .setMessage("Android zneplatnil klíč k heslům (nejspíš se zrušil nebo změnil zámek obrazovky). "
                            + "Uložená hesla už nejdou rozšifrovat. Můžeš je smazat a obnovit ze šifrované zálohy.")
                    .setPositiveButton("Smazat hesla", (d, w) -> {
                        Vault.get(a).wipe();
                        Toast.makeText(a, "Hesla smazána", Toast.LENGTH_SHORT).show();
                    })
                    .setNegativeButton("Zavřít", null)
                    .show();
            return;
        }
        Toast.makeText(a, "Hesla: " + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()), Toast.LENGTH_LONG).show();
    }
}
