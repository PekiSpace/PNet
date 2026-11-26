package cz.peki.web;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.drawable.Icon;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Build;
import android.os.IBinder;
import android.os.SystemClock;

/**
 * Přehrávání zvuku na pozadí: drží aplikaci naživu (služba v popředí s oznámením), dokud web přehrává
 * a aplikace není vidět. Oznámení a zamčená obrazovka mají přehrát / pozastavit, posun o 10 s a posuvník.
 */
public class MediaService extends Service {
    static final String ACTION_PLAY = "cz.peki.web.media.PLAY";
    static final String ACTION_PAUSE = "cz.peki.web.media.PAUSE";
    static final String ACTION_BACK = "cz.peki.web.media.BACK";
    static final String ACTION_FORWARD = "cz.peki.web.media.FORWARD";
    static final String ACTION_UPDATE = "cz.peki.web.media.UPDATE";
    private static final String CHANNEL = "media";
    private static final int ID = 7;

    /** Ovládání přehrávání ve webu (nastavuje BrowserActivity podle panelu, který hraje). */
    interface Controller {
        void play();

        void pause();

        void seekBy(double seconds);

        void seekTo(double seconds);
    }

    static Controller controller;

    // stav přehrávání (sdílený s BrowserActivity)
    static String title, artist;
    static boolean playing;
    static double duration, position, rate = 1;
    private static long positionAt;
    private static boolean running;

    private MediaSession session;

    /** Spustí službu (aplikace odchází do pozadí a web hraje). */
    static void start(Context c) {
        running = true;
        Intent i = new Intent(c, MediaService.class);
        try {
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
            else c.startService(i);
        } catch (Exception ignored) {
            running = false;
        }
    }

    static void stop(Context c) {
        running = false;
        c.stopService(new Intent(c, MediaService.class));
    }

    /** Změna stavu ve webu (hraje / stojí, pozice) – když služba běží, překreslí oznámení. */
    static void update(Context c, boolean isPlaying, double dur, double pos, double r) {
        playing = isPlaying;
        if (dur >= 0) duration = dur;
        if (pos >= 0) {
            position = pos;
            positionAt = SystemClock.elapsedRealtime();
        }
        if (r > 0) rate = r;
        if (!running) return;
        try {
            c.startService(new Intent(c, MediaService.class).setAction(ACTION_UPDATE));
        } catch (Exception ignored) {
        }
    }

    /** Odhad aktuální pozice přehrávání v sekundách. */
    static double currentPosition() {
        double p = position;
        if (playing && positionAt > 0) p += (SystemClock.elapsedRealtime() - positionAt) / 1000.0 * rate;
        return p;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        session = new MediaSession(this, "PBrowser");
        session.setCallback(new MediaSession.Callback() {
            @Override
            public void onPlay() {
                if (controller != null) controller.play();
            }

            @Override
            public void onPause() {
                if (controller != null) controller.pause();
            }

            @Override
            public void onSeekTo(long ms) {
                if (controller != null) controller.seekTo(ms / 1000.0);
            }

            @Override
            public void onRewind() {
                if (controller != null) controller.seekBy(-10);
            }

            @Override
            public void onFastForward() {
                if (controller != null) controller.seekBy(10);
            }

            @Override
            public void onSkipToPrevious() {
                onRewind();
            }

            @Override
            public void onSkipToNext() {
                onFastForward();
            }
        });
        session.setActive(true);
    }

    @Override
    public void onDestroy() {
        running = false;
        if (session != null) session.release();
        super.onDestroy();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : null;
        if (ACTION_PLAY.equals(action) && controller != null) controller.play();
        else if (ACTION_PAUSE.equals(action) && controller != null) controller.pause();
        else if (ACTION_BACK.equals(action) && controller != null) controller.seekBy(-10);
        else if (ACTION_FORWARD.equals(action) && controller != null) controller.seekBy(10);
        show();
        return START_NOT_STICKY;
    }

    private void show() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CHANNEL) == null) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "Přehrávání na pozadí", NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }

        // zamčená obrazovka a systémové ovládání médií
        MediaMetadata.Builder meta = new MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, title == null || title.isEmpty() ? "PBrowser" : title);
        if (artist != null) meta.putString(MediaMetadata.METADATA_KEY_ARTIST, artist);
        if (duration > 0 && !Double.isInfinite(duration)) meta.putLong(MediaMetadata.METADATA_KEY_DURATION, (long) (duration * 1000));
        session.setMetadata(meta.build());
        long actions = PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE
                | PlaybackState.ACTION_REWIND | PlaybackState.ACTION_FAST_FORWARD
                | PlaybackState.ACTION_SKIP_TO_PREVIOUS | PlaybackState.ACTION_SKIP_TO_NEXT;
        if (duration > 0) actions |= PlaybackState.ACTION_SEEK_TO;
        long pos = (long) (position * 1000);
        if (playing && positionAt > 0) pos += (long) ((SystemClock.elapsedRealtime() - positionAt) * rate);
        session.setPlaybackState(new PlaybackState.Builder()
                .setActions(actions)
                .setState(playing ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED, Math.max(0, pos),
                        playing ? (float) rate : 0f, SystemClock.elapsedRealtime())
                .build());

        int pf = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, BrowserActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), pf);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, CHANNEL) : new Notification.Builder(this);
        b.setSmallIcon(R.drawable.ic_movie)
                .setContentTitle(title == null || title.isEmpty() ? "PBrowser přehrává" : title)
                .setContentText(artist != null && !artist.isEmpty() ? artist : "Přehrává se na pozadí")
                .setContentIntent(open)
                .setOngoing(playing)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .addAction(action(R.drawable.ic_replay_10, "Zpět o 10 s", ACTION_BACK, 1))
                .addAction(playing ? action(R.drawable.ic_pause, "Pozastavit", ACTION_PAUSE, 2)
                        : action(R.drawable.ic_play, "Přehrát", ACTION_PLAY, 3))
                .addAction(action(R.drawable.ic_forward_10, "Vpřed o 10 s", ACTION_FORWARD, 4))
                .setStyle(new Notification.MediaStyle().setMediaSession(session.getSessionToken()).setShowActionsInCompactView(0, 1, 2));
        Notification n = b.build();
        try {
            if (Build.VERSION.SDK_INT >= 29) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
            else startForeground(ID, n);
        } catch (Exception e) {
            nm.notify(ID, n);
        }
        // pozastaveno: oznámení jde odsunout, služba nemusí držet popředí
        if (!playing) {
            if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_DETACH);
            else stopForeground(false);
        }
    }

    private Notification.Action action(int icon, String label, String act, int req) {
        PendingIntent pi = PendingIntent.getService(this, req, new Intent(this, MediaService.class).setAction(act),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Action.Builder(Icon.createWithResource(this, icon), label, pi).build();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
