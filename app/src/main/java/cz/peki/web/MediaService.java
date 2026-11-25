package cz.peki.web;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

/**
 * Přehrávání zvuku na pozadí: drží aplikaci naživu (služba v popředí s oznámením),
 * dokud web přehrává a aplikace není vidět. Oznámení má Pozastavit a Zastavit.
 */
public class MediaService extends Service {
    static final String ACTION_PAUSE = "cz.peki.web.media.PAUSE";
    static final String ACTION_STOP = "cz.peki.web.media.STOP";
    static final String EXTRA_TITLE = "title";
    private static final String CHANNEL = "media";

    /** Co má udělat prohlížeč (pozastavit média). Nastavuje BrowserActivity. */
    static Runnable onPause;

    static void start(Context c, String title) {
        Intent i = new Intent(c, MediaService.class).putExtra(EXTRA_TITLE, title);
        try {
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
            else c.startService(i);
        } catch (Exception ignored) {
        }
    }

    static void stop(Context c) {
        c.stopService(new Intent(c, MediaService.class));
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : null;
        if (ACTION_PAUSE.equals(action) || ACTION_STOP.equals(action)) {
            if (onPause != null) onPause.run();
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }
        String title = intent != null ? intent.getStringExtra(EXTRA_TITLE) : null;
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CHANNEL) == null) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "Přehrávání na pozadí", NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
        int pf = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, BrowserActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), pf);
        PendingIntent pause = PendingIntent.getService(this, 1, new Intent(this, MediaService.class).setAction(ACTION_PAUSE), pf);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, CHANNEL) : new Notification.Builder(this);
        b.setSmallIcon(R.drawable.ic_movie)
                .setContentTitle(title == null || title.isEmpty() ? "PBrowser přehrává" : title)
                .setContentText("Přehrává se na pozadí")
                .setContentIntent(open)
                .setOngoing(true)
                .addAction(new Notification.Action.Builder(null, "Pozastavit", pause).build());
        Notification n = b.build();
        if (Build.VERSION.SDK_INT >= 29) startForeground(7, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
        else startForeground(7, n);
        return START_NOT_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
