package com.mady.musicplayer;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.net.Uri;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

public class PlayerEngine {
    public static class Track {
        public String title, artist, category, query, videoId, thumb;
        public long durationSec;
        public Uri uri; public long durationMs;
        public boolean local;
        public String key() { return local && uri != null ? uri.toString() : title + "|" + artist; }
    }
    public interface Listener { void onState(); }
    public interface CatalogControl { void toggle(); void next(); void prev(); boolean playing(); }
    public CatalogControl catalogControl;
    public boolean catalogPlaying;
    private static PlayerEngine instance;
    public static synchronized PlayerEngine get() { if (instance == null) instance = new PlayerEngine(); return instance; }

    private MediaPlayer player;
    public final List<Track> queue = new ArrayList<>();
    public int index = -1;
    public boolean shuffle = false;
    public int repeat = 0; // 0 off, 1 all, 2 one
    public float speed = 1f;
    public Listener listener;
    private final Random random = new Random();

    public Track current() { return index >= 0 && index < queue.size() ? queue.get(index) : null; }
    public boolean isPlaying() { Track t=current(); if (t!=null && !t.local) return catalogPlaying; try { return player != null && player.isPlaying(); } catch (Exception e) { return false; } }
    public int position() { try { return player == null ? 0 : player.getCurrentPosition(); } catch (Exception e) { return 0; } }
    public int duration() { try { return player == null ? 0 : Math.max(0, player.getDuration()); } catch (Exception e) { return 0; } }
    public int sessionId() { return player == null ? 0 : player.getAudioSessionId(); }

    public void playQueue(Context ctx, List<Track> tracks, int start) {
        queue.clear(); queue.addAll(tracks); index = start; playCurrent(ctx);
    }
    public void playCurrent(Context ctx) {
        Track t = current(); if (t == null || t.uri == null) return;
        release();
        try {
            player = new MediaPlayer();
            player.setAudioAttributes(new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build());
            player.setDataSource(ctx, t.uri);
            player.setOnPreparedListener(mp -> { applySpeed(); mp.start(); notifyState(ctx); });
            player.setOnCompletionListener(mp -> {
                if (repeat == 2) { mp.seekTo(0); mp.start(); notifyState(ctx); }
                else next(ctx, true);
            });
            player.prepareAsync();
        } catch (Exception e) { notifyState(ctx); }
        notifyState(ctx);
    }
    public void toggle(Context ctx) {
        Track t=current(); if (t!=null && !t.local && catalogControl!=null) { catalogControl.toggle(); return; }
        if (player == null) { playCurrent(ctx); return; }
        try { if (player.isPlaying()) player.pause(); else player.start(); } catch (Exception ignored) {}
        notifyState(ctx);
    }
    public void next(Context ctx, boolean auto) {
        Track ct=current(); if (ct!=null && !ct.local && catalogControl!=null && !auto) { catalogControl.next(); return; }
        if (queue.isEmpty()) return;
        if (shuffle && queue.size() > 1) {
            int n; do { n = random.nextInt(queue.size()); } while (n == index);
            index = n;
        } else {
            index++;
            if (index >= queue.size()) {
                if (auto && repeat != 1) { index = queue.size() - 1; pause(ctx); return; }
                index = 0;
            }
        }
        playCurrent(ctx);
    }
    public void prev(Context ctx) {
        Track ct=current(); if (ct!=null && !ct.local && catalogControl!=null) { catalogControl.prev(); return; }
        if (queue.isEmpty()) return;
        if (position() > 4000) { seek(0); notifyState(ctx); return; }
        index = index <= 0 ? queue.size() - 1 : index - 1;
        playCurrent(ctx);
    }
    public void pause(Context ctx) { try { if (player != null && player.isPlaying()) player.pause(); } catch (Exception ignored) {} notifyState(ctx); }
    public void seek(int ms) { try { if (player != null) player.seekTo(ms); } catch (Exception ignored) {} }
    public void setSpeed(float s) { speed = s; applySpeed(); }
    private void applySpeed() {
        try { if (player != null) player.setPlaybackParams(player.getPlaybackParams().setSpeed(speed)); } catch (Exception ignored) {}
    }
    private void release() { try { if (player != null) { player.stop(); player.release(); } } catch (Exception ignored) {} player = null; }
    void notifyState(Context ctx) {
        PlaybackService.refresh(ctx);
        if (listener != null) listener.onState();
    }
}
