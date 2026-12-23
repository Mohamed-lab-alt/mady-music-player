package com.mady.musicplayer;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;
import android.widget.RemoteViews;

public class PlaybackService extends Service {
    public static final String ACTION_TOGGLE = "com.mady.musicplayer.TOGGLE";
    public static final String ACTION_NEXT = "com.mady.musicplayer.NEXT";
    public static final String ACTION_PREV = "com.mady.musicplayer.PREV";
    private static final String CHANNEL = "playback_popout";
    private static final int ID = 42;

    public static void refresh(Context ctx) {
        if (PlayerEngine.get().current() == null) return;
        Intent i = new Intent(ctx, PlaybackService.class);
        try {
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i); else ctx.startService(i);
        } catch (Exception ignored) {}
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        String a = intent == null ? null : intent.getAction();
        PlayerEngine e = PlayerEngine.get();
        if (ACTION_TOGGLE.equals(a)) e.toggle(this);
        else if (ACTION_NEXT.equals(a)) e.next(this, false);
        else if (ACTION_PREV.equals(a)) e.prev(this);
        startForeground(ID, buildNotification());
        return START_STICKY;
    }

    private PendingIntent actionIntent(String action, int code) {
        Intent i = new Intent(this, PlaybackService.class).setAction(action);
        return PendingIntent.getService(this, code, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private Notification buildNotification() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26 && nm != null) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "Now playing pop-out", NotificationManager.IMPORTANCE_HIGH);
            ch.setDescription("Heads-up player controls while music plays");
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
        PlayerEngine e = PlayerEngine.get();
        PlayerEngine.Track t = e.current();
        String title = t == null ? "Mady Music Player" : t.title;
        String artist = t == null ? "Murder Drones • Miku • Teto" : t.artist;
        RemoteViews rv = new RemoteViews(getPackageName(), R.layout.notification_player);
        rv.setTextViewText(R.id.notif_title, title);
        rv.setTextViewText(R.id.notif_artist, artist);
        rv.setTextViewText(R.id.notif_play, e.isPlaying() ? "⏸" : "▶");
        rv.setOnClickPendingIntent(R.id.notif_prev, actionIntent(ACTION_PREV, 1));
        rv.setOnClickPendingIntent(R.id.notif_play, actionIntent(ACTION_TOGGLE, 2));
        rv.setOnClickPendingIntent(R.id.notif_next, actionIntent(ACTION_NEXT, 3));
        Intent open = new Intent(this, MainActivity.class);
        PendingIntent content = PendingIntent.getActivity(this, 0, open,
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
            ? new Notification.Builder(this, CHANNEL) : new Notification.Builder(this);
        return b.setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(title).setContentText(artist)
            .setCustomContentView(rv).setCustomBigContentView(rv)
            .setStyle(new Notification.DecoratedCustomViewStyle())
            .setContentIntent(content)
            .setOngoing(e.isPlaying())
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .build();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
