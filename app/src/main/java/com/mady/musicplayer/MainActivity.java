package com.mady.musicplayer;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.DownloadManager;
import android.content.ContentUris;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.LruCache;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity implements PlayerEngine.CatalogControl {
    private static final String REPO = "Mohamed-lab-alt/mady-music-player";
    private static final String[] TABS = {"All", "Murder Drones", "Fan Songs", "Miku", "Teto", "Local", "Hidden", "Favorites", "Recent"};
    private static final int[] ACCENTS = {0xFF9D4EDD, 0xFF39C5BB, 0xFFFF6B9D, 0xFFFFC300, 0xFF7B2CBF};
    private static final String[] THEME_NAMES = {"Uzi Purple", "Miku Teal", "Teto Pink", "N Yellow", "Solver Violet"};

    private final List<PlayerEngine.Track> catalog = new ArrayList<>();
    private final List<PlayerEngine.Track> localTracks = new ArrayList<>();
    private final List<PlayerEngine.Track> shown = new ArrayList<>();
    private final ExecutorService io = Executors.newFixedThreadPool(6);
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final LruCache<String, Bitmap> thumbCache = new LruCache<>(8 * 1024 * 1024) {
        @Override protected int sizeOf(String k, Bitmap v) { return v.getByteCount(); }
    };

    private SharedPreferences prefs;
    private Set<String> favorites = new HashSet<>();
    private Set<String> savedOffline = new HashSet<>();
    private List<String> recentKeys = new ArrayList<>();
    private String tab = "All", search = "";
    private int accentIdx = 0, hiddenThresholdSec = 30;
    private float[] speeds = {0.75f, 1f, 1.25f, 1.5f, 2f};
    private int speedIdx = 1;

    private LinearLayout root, tabRow, miniPlayer;
    private ListView list;
    private TrackAdapter adapter;
    private TextView headerSub, miniTitle, miniArtist, miniPlay;
    private ImageView miniThumb, bgImage;

    private FrameLayout playerOverlay;
    private WebView web;
    private ImageView bigArt;
    private TextView pTitle, pArtist, pCur, pTotal, pPlay, pShuffle, pRepeat, pSpeed, pFav;
    private boolean seeking = false, ytReady = false, ytPlaying = false;
    private double ytPos = 0, ytDur = 0;
    private final Runnable ticker = new Runnable() {
        @Override public void run() { tick(); ui.postDelayed(this, 500); }
    };

    private int accent() { return ACCENTS[accentIdx]; }
    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = getSharedPreferences("mady", MODE_PRIVATE);
        accentIdx = prefs.getInt("theme", 0);
        hiddenThresholdSec = prefs.getInt("hiddenSec", 30);
        favorites = new HashSet<>(prefs.getStringSet("favs", new HashSet<>()));
        savedOffline = new HashSet<>(prefs.getStringSet("saved", new HashSet<>()));
        String rec = prefs.getString("recent", "");
        if (!rec.isEmpty()) Collections.addAll(recentKeys, rec.split("\n"));
        loadCatalog();
        buildUi();
        requestPerms();
        scanLocal();
        refreshList();
        PlayerEngine.get().catalogControl = this;
        PlayerEngine.get().listener = () -> ui.post(this::syncPlayerUi);
        ui.postDelayed(ticker, 500);
        checkUpdates(false);
    }

    @Override protected void onDestroy() { ui.removeCallbacks(ticker); super.onDestroy(); }
    @Override public void onBackPressed() {
        if (playerOverlay.getVisibility() == View.VISIBLE) { playerOverlay.setVisibility(View.GONE); syncMini(); }
        else super.onBackPressed();
    }

    private void requestPerms() {
        List<String> need = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 33) {
            if (checkSelfPermission(Manifest.permission.READ_MEDIA_AUDIO) != PackageManager.PERMISSION_GRANTED) need.add(Manifest.permission.READ_MEDIA_AUDIO);
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) need.add(Manifest.permission.POST_NOTIFICATIONS);
        } else if (checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) need.add(Manifest.permission.READ_EXTERNAL_STORAGE);
        if (!need.isEmpty()) requestPermissions(need.toArray(new String[0]), 7);
    }
    @Override public void onRequestPermissionsResult(int rc, String[] p, int[] r) { scanLocal(); refreshList(); }

    private void loadCatalog() {
        catalog.clear();
        try {
            String json;
            File f = new File(getFilesDir(), "catalog.json");
            if (f.exists()) json = new String(java.nio.file.Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
            else json = new String(readAll(getAssets().open("catalog.json")), StandardCharsets.UTF_8);
            JSONArray arr = new JSONArray(json);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                PlayerEngine.Track t = new PlayerEngine.Track();
                t.title = o.optString("title"); t.artist = o.optString("artist");
                t.category = o.optString("category"); t.query = o.optString("query");
                t.videoId = o.optString("videoId"); t.thumb = o.optString("thumb");
                if (t.thumb.isEmpty() && !t.videoId.isEmpty()) t.thumb = "https://i.ytimg.com/vi/" + t.videoId + "/hqdefault.jpg";
                t.durationSec = o.optLong("duration", 0); t.durationMs = t.durationSec * 1000;
                t.local = false;
                catalog.add(t);
            }
        } catch (Exception ignored) {}
    }
    private byte[] readAll(InputStream in) throws Exception {
        java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[8192]; int n;
        while ((n = in.read(buf)) > 0) o.write(buf, 0, n);
        return o.toByteArray();
    }

    private void scanLocal() {
        localTracks.clear();
        try {
            Uri col = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI;
            String[] proj = {MediaStore.Audio.Media._ID, MediaStore.Audio.Media.TITLE,
                    MediaStore.Audio.Media.ARTIST, MediaStore.Audio.Media.DURATION, MediaStore.Audio.Media.ALBUM_ID};
            Cursor c = getContentResolver().query(col, proj, MediaStore.Audio.Media.IS_MUSIC + "!=0", null,
                    MediaStore.Audio.Media.TITLE + " ASC");
            if (c != null) {
                while (c.moveToNext()) {
                    PlayerEngine.Track t = new PlayerEngine.Track();
                    long id = c.getLong(0);
                    t.title = c.getString(1); t.artist = c.getString(2);
                    if (t.artist == null || t.artist.equals("<unknown>")) t.artist = "Local file";
                    t.durationMs = c.getLong(3); t.durationSec = t.durationMs / 1000;
                    t.category = "Local"; t.local = true;
                    t.uri = ContentUris.withAppendedId(col, id);
                    t.thumb = "album:" + c.getLong(4);
                    localTracks.add(t);
                }
                c.close();
            }
        } catch (Exception ignored) {}
    }

    private boolean isHidden(PlayerEngine.Track t) {
        return t.local && t.durationSec > 0 && t.durationSec < hiddenThresholdSec;
    }

    private void refreshList() {
        shown.clear();
        List<PlayerEngine.Track> src = new ArrayList<>();
        switch (tab) {
            case "All": src.addAll(catalog); for (PlayerEngine.Track t : localTracks) if (!isHidden(t)) src.add(t); break;
            case "Local": for (PlayerEngine.Track t : localTracks) if (!isHidden(t)) src.add(t); break;
            case "Hidden": for (PlayerEngine.Track t : localTracks) if (isHidden(t)) src.add(t); break;
            case "Favorites":
                for (PlayerEngine.Track t : catalog) if (favorites.contains(t.key())) src.add(t);
                for (PlayerEngine.Track t : localTracks) if (favorites.contains(t.key())) src.add(t);
                break;
            case "Recent":
                for (String k : recentKeys) {
                    for (PlayerEngine.Track t : catalog) if (t.key().equals(k)) src.add(t);
                    for (PlayerEngine.Track t : localTracks) if (t.key().equals(k)) src.add(t);
                }
                break;
            default:
                for (PlayerEngine.Track t : catalog) if (tab.equals(t.category)) src.add(t);
        }
        String q = search.toLowerCase(Locale.ROOT).trim();
        for (PlayerEngine.Track t : src) {
            if (q.isEmpty() || t.title.toLowerCase(Locale.ROOT).contains(q) || t.artist.toLowerCase(Locale.ROOT).contains(q))
                shown.add(t);
        }
        if (adapter != null) adapter.notifyDataSetChanged();
        if (headerSub != null) headerSub.setText(shown.size() + " tracks • Murder Drones • Miku • Teto");
        buildTabs();
    }

    // ---------- UI helpers ----------
    private GradientDrawable rounded(int color, int radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color); g.setCornerRadius(dp(radiusDp));
        return g;
    }
    private TextView tv(String s, int sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s); t.setTextSize(sp); t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }
    private LinearLayout.LayoutParams lp(int w, int h) { return new LinearLayout.LayoutParams(w, h); }
    private String fmt(long sec) {
        if (sec < 0) sec = 0;
        long m = sec / 60, s = sec % 60;
        if (m >= 60) return String.format(Locale.US, "%d:%02d:%02d", m / 60, m % 60, s);
        return String.format(Locale.US, "%d:%02d", m, s);
    }
    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }

    private void buildUi() {
        FrameLayout frame = new FrameLayout(this);
        frame.setBackgroundColor(0xFF0D0A14);
        bgImage = new ImageView(this);
        bgImage.setScaleType(ImageView.ScaleType.CENTER_CROP);
        bgImage.setAlpha(0.25f);
        frame.addView(bgImage, new FrameLayout.LayoutParams(-1, -1));
        loadCustomBg();

        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        frame.addView(root, new FrameLayout.LayoutParams(-1, -1));

        // Header
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.VERTICAL);
        header.setPadding(dp(18), dp(20), dp(18), dp(10));
        GradientDrawable hg = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{accent(), 0xFF1A1025});
        header.setBackground(hg);
        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = tv("🎵 Mady Music", 26, Color.WHITE, true);
        titleRow.addView(title, lp(0, -2));
        ((LinearLayout.LayoutParams) title.getLayoutParams()).weight = 1;
        TextView themeBtn = tv("🎨", 22, Color.WHITE, false);
        themeBtn.setPadding(dp(10), dp(4), dp(10), dp(4));
        themeBtn.setOnClickListener(v -> cycleTheme());
        titleRow.addView(themeBtn);
        TextView menuBtn = tv("⋮", 26, Color.WHITE, true);
        menuBtn.setPadding(dp(10), dp(4), dp(6), dp(4));
        menuBtn.setOnClickListener(v -> showMenu());
        titleRow.addView(menuBtn);
        header.addView(titleRow);
        headerSub = tv("", 13, 0xFFE8DFF5, false);
        header.addView(headerSub);

        EditText searchBox = new EditText(this);
        searchBox.setHint("Search songs, artists…");
        searchBox.setHintTextColor(0xFF9A8FB0);
        searchBox.setTextColor(Color.WHITE);
        searchBox.setSingleLine(true);
        searchBox.setBackground(rounded(0xFF241A33, 24));
        searchBox.setPadding(dp(18), dp(10), dp(18), dp(10));
        LinearLayout.LayoutParams slp = lp(-1, -2); slp.topMargin = dp(12);
        header.addView(searchBox, slp);
        searchBox.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            public void onTextChanged(CharSequence s, int a, int b, int c) { search = s.toString(); refreshList(); }
            public void afterTextChanged(Editable s) {}
        });
        root.addView(header);

        HorizontalScrollView hsv = new HorizontalScrollView(this);
        hsv.setHorizontalScrollBarEnabled(false);
        tabRow = new LinearLayout(this);
        tabRow.setPadding(dp(12), dp(10), dp(12), dp(6));
        hsv.addView(tabRow);
        root.addView(hsv);

        list = new ListView(this);
        list.setDivider(null);
        list.setCacheColorHint(Color.TRANSPARENT);
        adapter = new TrackAdapter();
        list.setAdapter(adapter);
        list.setOnItemClickListener((p, v, pos, id) -> playFromShown(pos));
        root.addView(list, lp(-1, 0));
        ((LinearLayout.LayoutParams) list.getLayoutParams()).weight = 1;

        buildMiniPlayer();
        root.addView(miniPlayer);

        buildPlayerOverlay();
        frame.addView(playerOverlay, new FrameLayout.LayoutParams(-1, -1));
        setContentView(frame);
    }

    private void buildTabs() {
        if (tabRow == null) return;
        tabRow.removeAllViews();
        for (String t : TABS) {
            boolean sel = t.equals(tab);
            TextView chip = tv(t, 14, sel ? Color.WHITE : 0xFFCFC4E3, sel);
            chip.setBackground(rounded(sel ? accent() : 0xFF241A33, 20));
            chip.setPadding(dp(16), dp(8), dp(16), dp(8));
            LinearLayout.LayoutParams p = lp(-2, -2); p.rightMargin = dp(8);
            chip.setLayoutParams(p);
            chip.setOnClickListener(v -> { tab = t; refreshList(); });
            tabRow.addView(chip);
        }
    }

    private void buildMiniPlayer() {
        miniPlayer = new LinearLayout(this);
        miniPlayer.setGravity(Gravity.CENTER_VERTICAL);
        miniPlayer.setBackground(rounded(0xFF1E1530, 0));
        miniPlayer.setPadding(dp(12), dp(8), dp(12), dp(8));
        miniPlayer.setVisibility(View.GONE);
        miniThumb = new ImageView(this);
        miniThumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
        miniPlayer.addView(miniThumb, lp(dp(52), dp(52)));
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setPadding(dp(12), 0, dp(8), 0);
        miniTitle = tv("", 15, Color.WHITE, true); miniTitle.setSingleLine(true);
        miniArtist = tv("", 12, 0xFFB9A8D6, false); miniArtist.setSingleLine(true);
        texts.addView(miniTitle); texts.addView(miniArtist);
        miniPlayer.addView(texts, lp(0, -2));
        ((LinearLayout.LayoutParams) texts.getLayoutParams()).weight = 1;
        TextView prev = tv("⏮", 22, Color.WHITE, false);
        prev.setPadding(dp(8), dp(6), dp(8), dp(6));
        prev.setOnClickListener(v -> prevTrack());
        miniPlayer.addView(prev);
        miniPlay = tv("▶", 26, Color.WHITE, true);
        miniPlay.setBackground(rounded(accent(), 28));
        miniPlay.setPadding(dp(16), dp(8), dp(16), dp(8));
        miniPlay.setOnClickListener(v -> togglePlay());
        miniPlayer.addView(miniPlay);
        TextView next = tv("⏭", 22, Color.WHITE, false);
        next.setPadding(dp(8), dp(6), dp(8), dp(6));
        next.setOnClickListener(v -> nextTrack(false));
        miniPlayer.addView(next);
        miniPlayer.setOnClickListener(v -> openPlayer());
    }

    private void cycleTheme() {
        accentIdx = (accentIdx + 1) % ACCENTS.length;
        prefs.edit().putInt("theme", accentIdx).apply();
        toast(THEME_NAMES[accentIdx]);
        buildUi(); refreshList(); syncPlayerUi();
        if (PlayerEngine.get().current() != null) miniPlayer.setVisibility(View.VISIBLE);
    }

    private void loadCustomBg() {
        String uri = prefs.getString("bgUri", "");
        if (uri.isEmpty()) return;
        io.execute(() -> {
            try {
                InputStream in = getContentResolver().openInputStream(Uri.parse(uri));
                Bitmap bm = BitmapFactory.decodeStream(in);
                if (bm != null) ui.post(() -> bgImage.setImageBitmap(bm));
            } catch (Exception ignored) {}
        });
    }

    // ---------- thumbnails (disk-cached for offline browsing) ----------
    private File thumbFile(String key) {
        File dir = new File(getFilesDir(), "thumbs"); dir.mkdirs();
        return new File(dir, Integer.toHexString(key.hashCode()) + ".jpg");
    }
    private void loadThumb(PlayerEngine.Track t, ImageView iv, boolean big) {
        String url = t.thumb == null ? "" : t.thumb;
        if (big && !t.local && t.videoId != null && !t.videoId.isEmpty())
            url = "https://i.ytimg.com/vi/" + t.videoId + "/hqdefault.jpg";
        iv.setTag(url);
        iv.setBackground(rounded(0xFF2A1E42, 10));
        iv.setImageBitmap(null);
        if (url.isEmpty()) return;
        Bitmap cached = thumbCache.get(url);
        if (cached != null) { iv.setImageBitmap(cached); return; }
        final String u = url;
        io.execute(() -> {
            Bitmap bm = null;
            try {
                if (u.startsWith("album:")) {
                    long album = Long.parseLong(u.substring(6));
                    Uri art = Uri.parse("content://media/external/audio/albumart/" + album);
                    InputStream in = getContentResolver().openInputStream(art);
                    bm = BitmapFactory.decodeStream(in);
                } else {
                    File f = thumbFile(u);
                    if (f.exists()) bm = BitmapFactory.decodeFile(f.getPath());
                    if (bm == null) {
                        HttpURLConnection c = (HttpURLConnection) new URL(u).openConnection();
                        c.setConnectTimeout(8000); c.setReadTimeout(8000);
                        byte[] data = readAll(c.getInputStream());
                        try (FileOutputStream o = new FileOutputStream(f)) { o.write(data); }
                        bm = BitmapFactory.decodeByteArray(data, 0, data.length);
                    }
                }
            } catch (Exception ignored) {}
            if (bm != null) {
                thumbCache.put(u, bm);
                Bitmap fb = bm;
                ui.post(() -> { if (u.equals(iv.getTag())) iv.setImageBitmap(fb); });
            }
        });
    }

    // ---------- list ----------
    private class TrackAdapter extends BaseAdapter {
        public int getCount() { return shown.size(); }
        public Object getItem(int i) { return shown.get(i); }
        public long getItemId(int i) { return i; }
        public View getView(int pos, View convert, ViewGroup parent) {
            PlayerEngine.Track t = shown.get(pos);
            LinearLayout row = new LinearLayout(MainActivity.this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(14), dp(8), dp(10), dp(8));
            PlayerEngine.Track cur = PlayerEngine.get().current();
            boolean playingThis = cur != null && cur.key().equals(t.key());
            if (playingThis) row.setBackground(rounded(0xFF2A1B45, 14));

            ImageView thumb = new ImageView(MainActivity.this);
            thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
            row.addView(thumb, lp(dp(58), dp(58)));
            loadThumb(t, thumb, false);

            LinearLayout texts = new LinearLayout(MainActivity.this);
            texts.setOrientation(LinearLayout.VERTICAL);
            texts.setPadding(dp(14), 0, dp(6), 0);
            TextView title = tv((playingThis ? "♪ " : "") + t.title, 15, playingThis ? accent() : Color.WHITE, playingThis);
            title.setSingleLine(true);
            String sub = t.artist + (t.durationSec > 0 ? "  •  " + fmt(t.durationSec) : "")
                    + (t.local ? "  •  📁" : "  •  " + t.category)
                    + (savedOffline.contains(t.key()) ? "  •  ⬇ saved" : "");
            TextView artist = tv(sub, 12, 0xFFA995C9, false);
            artist.setSingleLine(true);
            texts.addView(title); texts.addView(artist);
            row.addView(texts, lp(0, -2));
            ((LinearLayout.LayoutParams) texts.getLayoutParams()).weight = 1;

            TextView fav = tv(favorites.contains(t.key()) ? "❤️" : "🤍", 17, Color.WHITE, false);
            fav.setPadding(dp(8), dp(10), dp(4), dp(10));
            fav.setOnClickListener(v -> toggleFav(t));
            row.addView(fav);
            if (!t.local) {
                TextView dl = tv(savedOffline.contains(t.key()) ? "✓" : "⬇", 18, 0xFFCFC4E3, true);
                dl.setPadding(dp(6), dp(10), dp(8), dp(10));
                dl.setOnClickListener(v -> saveOffline(t));
                row.addView(dl);
            }
            row.setLayoutParams(new AbsListView.LayoutParams(-1, dp(76)));
            return row;
        }
    }

    private void toggleFav(PlayerEngine.Track t) {
        if (favorites.contains(t.key())) favorites.remove(t.key()); else favorites.add(t.key());
        prefs.edit().putStringSet("favs", favorites).apply();
        adapter.notifyDataSetChanged(); syncPlayerUi();
    }

    /** Lawful offline save: caches artwork + metadata so the library browses offline.
     *  Catalog audio streams in-app via the official YouTube embed (YouTube rules
     *  don't allow downloading the audio), local files already play fully offline. */
    private void saveOffline(PlayerEngine.Track t) {
        savedOffline.add(t.key());
        prefs.edit().putStringSet("saved", savedOffline).apply();
        io.execute(() -> {
            try {
                if (t.thumb != null && t.thumb.startsWith("http")) {
                    File f = thumbFile(t.thumb);
                    if (!f.exists()) {
                        HttpURLConnection c = (HttpURLConnection) new URL(t.thumb).openConnection();
                        byte[] data = readAll(c.getInputStream());
                        try (FileOutputStream o = new FileOutputStream(f)) { o.write(data); }
                    }
                }
            } catch (Exception ignored) {}
            ui.post(() -> { toast("Saved ✓ artwork offline — song streams in-app"); adapter.notifyDataSetChanged(); });
        });
    }

    // ---------- full player (reference-style: big rounded artwork) ----------
    private WaveformView wave;
    private TextView pLyric, pMenu;
    private FrameLayout artCard;
    private int artColor = 0xFF1A1025;
    private final List<double[]> lyricTimes = new ArrayList<>();
    private final List<String> lyricLines = new ArrayList<>();
    private String lyricKey = "";

    private void buildPlayerOverlay() {
        playerOverlay = new FrameLayout(this);
        playerOverlay.setBackgroundColor(0xFF14101F);
        playerOverlay.setVisibility(View.GONE);
        bigArt = new ImageView(this);
        bigArt.setScaleType(ImageView.ScaleType.CENTER_CROP);
        bigArt.setAlpha(0.30f);
        playerOverlay.addView(bigArt, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(22), dp(14), dp(22), dp(16));
        playerOverlay.addView(col, new FrameLayout.LayoutParams(-1, -1));

        // top: down | NOW PLAYING | heart menu
        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView down = tv("⌄", 32, Color.WHITE, true);
        down.setPadding(dp(4), 0, dp(14), 0);
        down.setOnClickListener(v -> { playerOverlay.setVisibility(View.GONE); syncMini(); });
        top.addView(down);
        TextView now = tv("NOW PLAYING", 12, 0xFFCFC4E3, true);
        now.setGravity(Gravity.CENTER);
        top.addView(now, lp(0, -2));
        ((LinearLayout.LayoutParams) now.getLayoutParams()).weight = 1;
        pFav = tv("🤍", 21, Color.WHITE, false);
        pFav.setPadding(dp(8), dp(4), dp(8), dp(4));
        pFav.setOnClickListener(v -> { PlayerEngine.Track t = PlayerEngine.get().current(); if (t != null) toggleFav(t); });
        top.addView(pFav);
        pMenu = tv("⋮", 26, Color.WHITE, true);
        pMenu.setPadding(dp(8), dp(4), dp(4), dp(4));
        pMenu.setOnClickListener(v -> showMenu());
        top.addView(pMenu);
        col.addView(top);

        // big rounded artwork card; YouTube embed fills it (center-cropped) for catalog,
        // static artwork for local files
        artCard = new FrameLayout(this);
        int screenW = getResources().getDisplayMetrics().widthPixels;
        int artSize = Math.min(screenW - dp(44), dp(380));
        LinearLayout.LayoutParams artLp = lp(artSize, artSize);
        artLp.topMargin = dp(16);
        artLp.gravity = Gravity.CENTER_HORIZONTAL;
        ImageView artImg = new ImageView(this);
        artImg.setScaleType(ImageView.ScaleType.CENTER_CROP);
        artImg.setTag("artImg");
        artCard.addView(artImg, new FrameLayout.LayoutParams(-1, -1));
        web = new WebView(this);
        WebSettings ws = web.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setMediaPlaybackRequiresUserGesture(false);
        ws.setDomStorageEnabled(true);
        web.setWebChromeClient(new WebChromeClient());
        web.addJavascriptInterface(this, "Android");
        web.setBackgroundColor(Color.BLACK);
        artCard.addView(web, new FrameLayout.LayoutParams(-1, -1));
        // v2.2.0: artwork covers the YouTube card (no YouTube logo/error screen);
        // the embed keeps playing underneath, controls are the app's own.
        artImg.bringToFront();
        // rounded corners clip
        GradientDrawable clip = new GradientDrawable();
        clip.setCornerRadius(dp(28)); clip.setColor(Color.BLACK);
        artCard.setBackground(clip);
        artCard.setClipToOutline(true);
        artCard.setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override public void getOutline(View v, android.graphics.Outline o) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), dp(28));
            }
        });
        artCard.setElevation(dp(12));
        col.addView(artCard, artLp);

        // title / artist + heart
        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams trLp = lp(-1, -2); trLp.topMargin = dp(22);
        LinearLayout tt = new LinearLayout(this);
        tt.setOrientation(LinearLayout.VERTICAL);
        pTitle = tv("", 22, Color.WHITE, true); pTitle.setSingleLine(true);
        pArtist = tv("", 15, 0xFFC9B8E8, false); pArtist.setSingleLine(true);
        tt.addView(pTitle); tt.addView(pArtist);
        titleRow.addView(tt, lp(0, -2));
        ((LinearLayout.LayoutParams) tt.getLayoutParams()).weight = 1;
        TextView heart2 = tv("♥", 24, accent(), false);
        heart2.setPadding(dp(10), dp(6), dp(2), dp(6));
        heart2.setOnClickListener(v -> { PlayerEngine.Track t = PlayerEngine.get().current(); if (t != null) toggleFav(t); });
        titleRow.addView(heart2);
        col.addView(titleRow, trLp);

        // waveform seek
        wave = new WaveformView(this);
        LinearLayout.LayoutParams wLp = lp(-1, dp(54));
        wLp.topMargin = dp(16);
        col.addView(wave, wLp);
        wave.setOnSeek(frac -> {
            double dur = currentDurationSec();
            pCur.setText(fmt(Math.round(dur * frac)));
            seekToSec(dur * frac);
        });

        LinearLayout times = new LinearLayout(this);
        pCur = tv("0:00", 13, Color.WHITE, true);
        times.addView(pCur, lp(0, -2));
        ((LinearLayout.LayoutParams) pCur.getLayoutParams()).weight = 1;
        pTotal = tv("0:00", 13, 0xFFC9B8E8, false);
        times.addView(pTotal);
        col.addView(times);

        // big controls
        LinearLayout controls = new LinearLayout(this);
        controls.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams clp = lp(-1, -2); clp.topMargin = dp(10);
        pShuffle = controlBtn("🔀", 20);
        pShuffle.setOnClickListener(v -> {
            PlayerEngine e = PlayerEngine.get(); e.shuffle = !e.shuffle;
            toast(e.shuffle ? "Shuffle on" : "Shuffle off"); syncPlayerUi();
        });
        controls.addView(pShuffle);
        TextView prev = controlBtn("⏮", 36);
        prev.setOnClickListener(v -> prevTrack());
        controls.addView(prev);
        pPlay = tv("▶", 38, Color.WHITE, true);
        pPlay.setGravity(Gravity.CENTER);
        pPlay.setBackground(rounded(accent(), 44));
        pPlay.setLayoutParams(lp(dp(86), dp(86)));
        pPlay.setOnClickListener(v -> togglePlay());
        controls.addView(pPlay);
        TextView next = controlBtn("⏭", 36);
        next.setOnClickListener(v -> nextTrack(false));
        controls.addView(next);
        pRepeat = controlBtn("🔁", 20);
        pRepeat.setOnClickListener(v -> {
            PlayerEngine e = PlayerEngine.get(); e.repeat = (e.repeat + 1) % 3;
            toast(e.repeat == 0 ? "Repeat off" : e.repeat == 1 ? "Repeat all" : "Repeat one");
            syncPlayerUi();
        });
        controls.addView(pRepeat);
        col.addView(controls, clp);

        // lyrics line
        pLyric = tv("♪", 16, Color.WHITE, true);
        pLyric.setGravity(Gravity.CENTER);
        pLyric.setSingleLine(true);
        LinearLayout.LayoutParams lyLp = lp(-1, -2); lyLp.topMargin = dp(18);
        col.addView(pLyric, lyLp);

        // bottom: EQ | speed | queue | share | sleep
        LinearLayout extra = new LinearLayout(this);
        extra.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams elp = lp(-1, -2); elp.topMargin = dp(8);
        TextView eqBtn = controlBtn("🎚 EQ", 15);
        eqBtn.setOnClickListener(v -> showEq());
        extra.addView(eqBtn);
        pSpeed = controlBtn("1.0x", 15);
        pSpeed.setOnClickListener(v -> cycleSpeed());
        extra.addView(pSpeed);
        TextView queueBtn = controlBtn("📜 Queue", 15);
        queueBtn.setOnClickListener(v -> showQueue());
        extra.addView(queueBtn);
        TextView shareBtn = controlBtn("↗", 17);
        shareBtn.setOnClickListener(v -> shareCurrent());
        extra.addView(shareBtn);
        TextView sleepBtn = controlBtn("🌙", 17);
        sleepBtn.setOnClickListener(v -> sleepTimer());
        extra.addView(sleepBtn);
        col.addView(extra, elp);
    }

    /** Waveform seek bar like the reference: rounded bars, played part in accent. */
    private class WaveformView extends View {
        interface OnSeek { void seek(double frac); }
        private OnSeek cb;
        private double frac = 0;
        private final float[] bars = new float[56];
        WaveformView(Context c) {
            super(c);
            java.util.Random r = new java.util.Random(42);
            for (int i = 0; i < bars.length; i++)
                bars[i] = 0.25f + 0.75f * (float) Math.abs(Math.sin(i * 0.55) * 0.6 + r.nextFloat() * 0.4);
        }
        void setOnSeek(OnSeek cb) { this.cb = cb; }
        void setFrac(double f) { frac = Math.max(0, Math.min(1, f)); invalidate(); }
        @Override protected void onDraw(android.graphics.Canvas canvas) {
            super.onDraw(canvas);
            float w = getWidth(), h = getHeight();
            float bw = w / bars.length;
            android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
            p.setStrokeCap(android.graphics.Paint.Cap.ROUND);
            p.setStrokeWidth(Math.max(3f, bw * 0.45f));
            for (int i = 0; i < bars.length; i++) {
                float x = bw * i + bw / 2;
                float bh = bars[i] * h * 0.92f;
                p.setColor(i / (float) bars.length <= frac ? accent() : 0x66FFFFFF);
                canvas.drawLine(x, (h - bh) / 2, x, (h + bh) / 2, p);
            }
        }
        @Override public boolean onTouchEvent(android.view.MotionEvent e) {
            if (e.getAction() == android.view.MotionEvent.ACTION_DOWN
                    || e.getAction() == android.view.MotionEvent.ACTION_MOVE) {
                double f = Math.max(0, Math.min(1, e.getX() / getWidth()));
                setFrac(f);
                if (e.getAction() == android.view.MotionEvent.ACTION_DOWN && cb != null) cb.seek(f);
                return true;
            }
            if (e.getAction() == android.view.MotionEvent.ACTION_UP && cb != null)
                cb.seek(Math.max(0, Math.min(1, e.getX() / getWidth())));
            return true;
        }
    }

    private void applyArtworkColor(Bitmap bm) {
        if (bm == null) return;
        io.execute(() -> {
            try {
                Bitmap small = Bitmap.createScaledBitmap(bm, 24, 24, true);
                long r = 0, g = 0, b = 0; int n = 0;
                for (int x = 0; x < 24; x++) for (int y = 0; y < 24; y++) {
                    int px = small.getPixel(x, y);
                    r += Color.red(px); g += Color.green(px); b += Color.blue(px); n++;
                }
                int avg = Color.rgb((int) (r / n), (int) (g / n), (int) (b / n));
                // darken for background gradient
                int dark = Color.rgb(Color.red(avg) / 3, Color.green(avg) / 3, Color.blue(avg) / 3);
                int mid = Color.rgb(Color.red(avg) / 2, Color.green(avg) / 2, Color.blue(avg) / 2);
                ui.post(() -> {
                    artColor = avg;
                    GradientDrawable gd = new GradientDrawable(
                            GradientDrawable.Orientation.TOP_BOTTOM, new int[]{mid, dark, 0xFF0D0A14});
                    playerOverlay.setBackground(gd);
                });
            } catch (Exception ignored) {}
        });
    }

    private void fetchLyrics(PlayerEngine.Track t) {
        if (t.key().equals(lyricKey)) return;
        lyricKey = t.key();
        lyricTimes.clear(); lyricLines.clear();
        pLyric.setText("♪ " + t.title);
        io.execute(() -> {
            try {
                String title = t.title.replaceAll("—.*", "").trim();
                String url = "https://lrclib.net/api/search?track_name="
                        + java.net.URLEncoder.encode(title, "UTF-8");
                JSONArray arr = new JSONArray(fetch(url));
                for (int i = 0; i < arr.length(); i++) {
                    String synced = arr.getJSONObject(i).optString("syncedLyrics");
                    if (synced.isEmpty()) continue;
                    List<double[]> times = new ArrayList<>();
                    List<String> lines = new ArrayList<>();
                    for (String line : synced.split("\n")) {
                        java.util.regex.Matcher m = java.util.regex.Pattern
                                .compile("\\[(\\d+):(\\d+(?:\\.\\d+)?)\\]\\s*(.*)").matcher(line);
                        if (m.find() && !m.group(3).trim().isEmpty()) {
                            times.add(new double[]{Integer.parseInt(m.group(1)) * 60 + Double.parseDouble(m.group(2))});
                            lines.add(m.group(3).trim());
                        }
                    }
                    if (!lines.isEmpty()) {
                        ui.post(() -> {
                            if (!t.key().equals(lyricKey)) return;
                            lyricTimes.clear(); lyricTimes.addAll(times);
                            lyricLines.clear(); lyricLines.addAll(lines);
                        });
                        return;
                    }
                }
            } catch (Exception ignored) {}
        });
    }

    private void updateLyricLine(double posSec) {
        if (lyricLines.isEmpty()) return;
        int idx = -1;
        for (int i = 0; i < lyricTimes.size(); i++) {
            if (lyricTimes.get(i)[0] <= posSec) idx = i; else break;
        }
        if (idx >= 0) pLyric.setText(lyricLines.get(idx));
    }

    private android.media.audiofx.Equalizer equalizer;
    private void showEq() {
        PlayerEngine.Track t = PlayerEngine.get().current();
        if (t == null || !t.local) { toast("EQ works on your local files 🎚"); return; }
        try {
            if (equalizer == null) {
                equalizer = new android.media.audiofx.Equalizer(0, PlayerEngine.get().sessionId());
                equalizer.setEnabled(true);
            }
            String[] presets = new String[equalizer.getNumberOfPresets()];
            for (short i = 0; i < presets.length; i++) presets[i] = equalizer.getPresetName(i);
            new AlertDialog.Builder(this).setTitle("🎚 Equalizer")
                .setItems(presets, (d, w) -> { equalizer.usePreset((short) w); toast(presets[w]); })
                .show();
        } catch (Exception e) { toast("EQ not available"); }
    }

    private TextView controlBtn(String s, int sp) {
        TextView t = tv(s, sp, Color.WHITE, false);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(16), dp(12), dp(16), dp(12));
        return t;
    }

    private void openPlayer() {
        if (PlayerEngine.get().current() == null) return;
        playerOverlay.setVisibility(View.VISIBLE);
        miniPlayer.setVisibility(View.GONE);
        syncPlayerUi();
    }

    // ---------- playback ----------
    private void playFromShown(int pos) {
        ytErrorSkips = 0;
        PlayerEngine e = PlayerEngine.get();
        e.queue.clear(); e.queue.addAll(shown); e.index = pos;
        startCurrent();
        openPlayer();
    }

    private void startCurrent() {
        PlayerEngine e = PlayerEngine.get();
        PlayerEngine.Track t = e.current();
        if (t == null) return;
        recentKeys.remove(t.key());
        recentKeys.add(0, t.key());
        while (recentKeys.size() > 50) recentKeys.remove(recentKeys.size() - 1);
        prefs.edit().putString("recent", String.join("\n", recentKeys)).apply();
        ytPos = 0; ytDur = t.durationSec;
        if (t.local) {
            ytPlaying = false; e.catalogPlaying = false;
            js("if(window.player&&player.pauseVideo)player.pauseVideo();");
            e.playCurrent(this);
        } else {
            e.pause(this);
            loadYouTube(t.videoId);
            ytPlaying = true; e.catalogPlaying = true;
            PlaybackService.refresh(this);
        }
        adapter.notifyDataSetChanged();
        syncPlayerUi();
    }

    private int ytErrorSkips = 0;
    private String ytLoadingId = "";
    /** Called from JS when the embed errors (e.g. 101/150/152 embed-blocked):
     *  auto-skip to the next track instead of showing YouTube's error card. */
    @android.webkit.JavascriptInterface
    public void onYtError(String code) {
        ui.post(() -> {
            PlayerEngine.Track t = PlayerEngine.get().current();
            if (t == null || t.local || !t.videoId.equals(ytLoadingId)) return;
            if (ytErrorSkips >= 5) { ytPlaying = false; PlayerEngine.get().catalogPlaying = false; toast("Stream blocked — tap next ⏭"); syncPlayerUi(); return; }
            ytErrorSkips++;
            toast("Stream blocked, skipping… ⏭");
            nextTrack(true);
        });
    }
    private void loadYouTube(String videoId) {
        if (videoId == null || videoId.isEmpty()) { toast("No stream for this track yet"); return; }
        ytReady = false;
        ytLoadingId = videoId;
        // v2.2.0 fix for Error 152-4: the embed must identify a third-party
        // embedder. Loading with base URL youtube.com made YouTube deny the
        // embedder identity (152) even for embeddable videos. Use the app's
        // own origin + playerVars.origin + youtube-nocookie host.
        String origin = "https://mady.musicplayer";
        String html = "<!DOCTYPE html><html><head><meta name='viewport' content='width=device-width,initial-scale=1'>"
            + "<style>html,body{margin:0;background:#000;height:100%;overflow:hidden}#p{width:100%;height:100%}</style></head><body>"
            + "<div id='p'></div><script src='https://www.youtube.com/iframe_api'></script><script>"
            + "var player;function onYouTubeIframeAPIReady(){player=new YT.Player('p',{host:'https://www.youtube-nocookie.com',videoId:'" + videoId + "',"
            + "playerVars:{autoplay:1,controls:0,playsinline:1,rel:0,modestbranding:1,origin:'" + origin + "',widget_referrer:'" + origin + "/'},"
            + "events:{onReady:function(e){e.target.playVideo();},"
            + "onError:function(e){if(window.Android)Android.onYtError(''+e.data);},"
            + "onStateChange:function(e){window._state=e.data;}}});}"
            + "</script></body></html>";
        web.loadDataWithBaseURL(origin, html, "text/html", "utf-8", null);
    }

    private void js(String code) { try { web.evaluateJavascript(code, null); } catch (Exception ignored) {} }

    @Override public void toggle() { togglePlay(); }
    @Override public void next() { nextTrack(false); }
    @Override public void prev() { prevTrack(); }
    @Override public boolean playing() { return ytPlaying; }

    private void togglePlay() {
        PlayerEngine e = PlayerEngine.get();
        PlayerEngine.Track t = e.current();
        if (t == null) return;
        if (t.local) { e.toggle(this); }
        else {
            if (ytPlaying) { js("if(window.player)player.pauseVideo();"); ytPlaying = false; }
            else { js("if(window.player)player.playVideo();"); ytPlaying = true; }
            e.catalogPlaying = ytPlaying;
            PlaybackService.refresh(this);
        }
        syncPlayerUi();
    }

    private void nextTrack(boolean auto) {
        PlayerEngine e = PlayerEngine.get();
        if (e.queue.isEmpty()) return;
        if (e.shuffle && e.queue.size() > 1) {
            int n; do { n = (int) (Math.random() * e.queue.size()); } while (n == e.index);
            e.index = n;
        } else {
            e.index++;
            if (e.index >= e.queue.size()) {
                if (auto && e.repeat != 1) { e.index = e.queue.size() - 1; ytPlaying = false; e.catalogPlaying = false; syncPlayerUi(); return; }
                e.index = 0;
            }
        }
        startCurrent();
    }

    private void prevTrack() {
        PlayerEngine e = PlayerEngine.get();
        if (e.queue.isEmpty()) return;
        if (currentPosSec() > 4) { seekToSec(0); return; }
        e.index = e.index <= 0 ? e.queue.size() - 1 : e.index - 1;
        startCurrent();
    }

    private double currentPosSec() {
        PlayerEngine.Track t = PlayerEngine.get().current();
        if (t == null) return 0;
        return t.local ? PlayerEngine.get().position() / 1000.0 : ytPos;
    }
    private double currentDurationSec() {
        PlayerEngine.Track t = PlayerEngine.get().current();
        if (t == null) return 0;
        if (t.local) { int d = PlayerEngine.get().duration(); return d > 0 ? d / 1000.0 : t.durationSec; }
        return ytDur > 0 ? ytDur : t.durationSec;
    }
    private void seekToSec(double sec) {
        PlayerEngine.Track t = PlayerEngine.get().current();
        if (t == null) return;
        if (t.local) PlayerEngine.get().seek((int) (sec * 1000));
        else { ytPos = sec; js("if(window.player)player.seekTo(" + sec + ",true);"); }
        syncPlayerUi();
    }

    private void cycleSpeed() {
        speedIdx = (speedIdx + 1) % speeds.length;
        float s = speeds[speedIdx];
        PlayerEngine e = PlayerEngine.get();
        e.setSpeed(s);
        js("if(window.player)player.setPlaybackRate(" + s + ");");
        pSpeed.setText(s + "x");
        toast("Speed " + s + "x");
    }

    private void tick() {
        PlayerEngine e = PlayerEngine.get();
        PlayerEngine.Track t = e.current();
        if (t != null && !t.local && web != null) {
            web.evaluateJavascript(
                "(function(){if(!window.player||!player.getCurrentTime)return '-1';"
                + "return player.getCurrentTime()+'|'+player.getDuration()+'|'+window._state;})()",
                v -> {
                    if (v == null || v.equals("null")) return;
                    String s = v.replace("\"", "");
                    String[] parts = s.split("\\|");
                    if (parts.length == 3) {
                        try {
                            ytPos = Double.parseDouble(parts[0]);
                            double d = Double.parseDouble(parts[1]);
                            if (d > 0) ytDur = d;
                            int state = Integer.parseInt(parts[2].trim());
                            ytReady = true;
                            boolean was = ytPlaying;
                            ytPlaying = state == 1;
                            e.catalogPlaying = ytPlaying;
                            if (state == 0) { // ended
                                if (e.repeat == 2) { seekToSec(0); js("player.playVideo();"); }
                                else nextTrack(true);
                            }
                            if (was != ytPlaying) { PlaybackService.refresh(this); syncPlayerUi(); }
                        } catch (Exception ignored) {}
                    }
                });
        }
        if (playerOverlay.getVisibility() == View.VISIBLE && t != null) {
            double dur = currentDurationSec(), pos = currentPosSec();
            if (wave != null && dur > 0) wave.setFrac(pos / dur);
            pCur.setText(fmt(Math.round(pos)));
            pTotal.setText(fmt(Math.round(dur)));
            updateLyricLine(pos);
        }
    }

    private void syncMini() {
        PlayerEngine.Track t = PlayerEngine.get().current();
        if (t == null) { miniPlayer.setVisibility(View.GONE); return; }
        if (playerOverlay.getVisibility() != View.VISIBLE) miniPlayer.setVisibility(View.VISIBLE);
        miniTitle.setText(t.title);
        miniArtist.setText(t.artist);
        miniPlay.setText(PlayerEngine.get().isPlaying() ? "⏸" : "▶");
        miniPlay.setBackground(rounded(accent(), 28));
        loadThumb(t, miniThumb, false);
    }

    private void syncPlayerUi() {
        PlayerEngine e = PlayerEngine.get();
        PlayerEngine.Track t = e.current();
        syncMini();
        if (t == null) return;
        pTitle.setText(t.title);
        pArtist.setText(t.artist + "  •  " + t.category);
        pPlay.setText(e.isPlaying() ? "⏸" : "▶");
        pPlay.setBackground(rounded(accent(), 40));
        pFav.setText(favorites.contains(t.key()) ? "❤️" : "🤍");
        pShuffle.setAlpha(e.shuffle ? 1f : 0.45f);
        pRepeat.setAlpha(e.repeat == 0 ? 0.45f : 1f);
        pRepeat.setText(e.repeat == 2 ? "🔂" : "🔁");
        pTotal.setText(fmt(Math.round(currentDurationSec())));
        loadThumb(t, bigArt, true);
        ImageView artImg = artCard.findViewWithTag("artImg");
        if (artImg != null) loadThumb(t, artImg, true);
        web.setVisibility(t.local ? View.GONE : View.VISIBLE);
        Bitmap bm = t.thumb == null ? null : thumbCache.get(t.thumb);
        if (bm != null) applyArtworkColor(bm);
        else if (t.thumb != null) io.execute(() -> {
            try {
                Bitmap b2 = null;
                File f = thumbFile(t.thumb);
                if (f.exists()) b2 = BitmapFactory.decodeFile(f.getPath());
                if (b2 != null) { Bitmap fb = b2; ui.post(() -> applyArtworkColor(fb)); }
            } catch (Exception ignored) {}
        });
        fetchLyrics(t);
        if (adapter != null) adapter.notifyDataSetChanged();
    }

    // ---------- menu / extras ----------
    private void showMenu() {
        String[] items = {
            "🎨 Theme: " + THEME_NAMES[accentIdx],
            "🖼 Custom background",
            "🙈 Hidden folder: under " + hiddenThresholdSec + "s",
            "▶ Play all / 🔀 Shuffle all",
            "🔄 Check for updates",
            "ℹ About / version " + versionName()
        };
        new AlertDialog.Builder(this).setTitle("Mady Music Player")
            .setItems(items, (d, w) -> {
                switch (w) {
                    case 0: cycleTheme(); break;
                    case 1:
                        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                        i.setType("image/*"); i.addCategory(Intent.CATEGORY_OPENABLE);
                        startActivityForResult(i, 42);
                        break;
                    case 2:
                        hiddenThresholdSec = hiddenThresholdSec == 10 ? 30 : hiddenThresholdSec == 30 ? 60 : 10;
                        prefs.edit().putInt("hiddenSec", hiddenThresholdSec).apply();
                        toast("Hidden folder: songs under " + hiddenThresholdSec + "s");
                        refreshList();
                        break;
                    case 3:
                        if (!shown.isEmpty()) {
                            PlayerEngine.get().shuffle = true;
                            playFromShown((int) (Math.random() * shown.size()));
                        }
                        break;
                    case 4: checkUpdates(true); break;
                    case 5:
                        new AlertDialog.Builder(this).setTitle("About")
                            .setMessage("Version " + versionName() + "\n\nMurder Drones (105) + fan songs (26) + Miku (157) + Teto (77) with thumbnails, playing inside the app via the official YouTube player — big artwork, seek bar, queue, shuffle/repeat, speed, sleep timer. Your local files play fully offline; short tracks hide in the Hidden folder like Lark Player.\n\n⬇ saves artwork offline for browsing; catalog audio streams (YouTube doesn't allow audio downloads). Catalog + app updates arrive from GitHub inside the app.")
                            .setPositiveButton("OK", null).show();
                        break;
                }
            }).show();
    }

    @Override protected void onActivityResult(int rc, int res, Intent data) {
        super.onActivityResult(rc, res, data);
        if (rc == 42 && res == RESULT_OK && data != null && data.getData() != null) {
            Uri uri = data.getData();
            try { getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION); } catch (Exception ignored) {}
            prefs.edit().putString("bgUri", uri.toString()).apply();
            loadCustomBg();
            toast("Background set 🖼");
        }
    }

    private void showQueue() {
        PlayerEngine e = PlayerEngine.get();
        if (e.queue.isEmpty()) { toast("Queue is empty"); return; }
        String[] names = new String[e.queue.size()];
        for (int i = 0; i < names.length; i++)
            names[i] = (i == e.index ? "♪ " : "") + e.queue.get(i).title + " — " + e.queue.get(i).artist;
        new AlertDialog.Builder(this).setTitle("Queue (" + names.length + ")")
            .setItems(names, (d, w) -> { e.index = w; startCurrent(); }).show();
    }

    private void shareCurrent() {
        PlayerEngine.Track t = PlayerEngine.get().current();
        if (t == null) return;
        String text = t.title + " — " + t.artist
            + (t.videoId != null && !t.videoId.isEmpty() ? "\nhttps://youtu.be/" + t.videoId : "");
        Intent i = new Intent(Intent.ACTION_SEND);
        i.setType("text/plain"); i.putExtra(Intent.EXTRA_TEXT, text);
        startActivity(Intent.createChooser(i, "Share song"));
    }

    private void sleepTimer() {
        String[] opts = {"Off", "5 minutes", "15 minutes", "30 minutes", "60 minutes"};
        int[] mins = {0, 5, 15, 30, 60};
        new AlertDialog.Builder(this).setTitle("🌙 Sleep timer")
            .setItems(opts, (d, w) -> {
                ui.removeCallbacks(sleepRunnable);
                if (mins[w] > 0) {
                    ui.postDelayed(sleepRunnable, mins[w] * 60_000L);
                    toast("Sleep in " + mins[w] + " min 🌙");
                } else toast("Sleep timer off");
            }).show();
    }
    private final Runnable sleepRunnable = () -> {
        PlayerEngine e = PlayerEngine.get();
        PlayerEngine.Track t = e.current();
        if (t != null && t.local) e.pause(this);
        else { js("if(window.player)player.pauseVideo();"); ytPlaying = false; e.catalogPlaying = false; }
        syncPlayerUi();
    };

    // ---------- OTA updates ----------
    private String versionName() {
        try { return getPackageManager().getPackageInfo(getPackageName(), 0).versionName; }
        catch (Exception e) { return "2.0.0"; }
    }
    private String fetch(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(10000); c.setReadTimeout(10000);
        c.setRequestProperty("Accept", "application/vnd.github+json");
        BufferedReader r = new BufferedReader(new InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder(); String line;
        while ((line = r.readLine()) != null) sb.append(line);
        return sb.toString();
    }
    private int compareVersions(String a, String b) {
        String[] pa = a.replace("v", "").split("\\."), pb = b.replace("v", "").split("\\.");
        for (int i = 0; i < Math.max(pa.length, pb.length); i++) {
            int x = i < pa.length ? parseInt(pa[i]) : 0, y = i < pb.length ? parseInt(pb[i]) : 0;
            if (x != y) return x - y;
        }
        return 0;
    }
    private int parseInt(String s) { try { return Integer.parseInt(s.replaceAll("[^0-9]", "")); } catch (Exception e) { return 0; } }

    private void checkUpdates(boolean loud) {
        io.execute(() -> {
            try {
                String json = fetch("https://raw.githubusercontent.com/" + REPO + "/main/catalog.json");
                JSONArray arr = new JSONArray(json);
                if (arr.length() >= catalog.size() && arr.length() > 0
                        && !arr.getJSONObject(0).optString("videoId").isEmpty()) {
                    try (FileOutputStream o = new FileOutputStream(new File(getFilesDir(), "catalog.json"))) {
                        o.write(json.getBytes(StandardCharsets.UTF_8));
                    }
                    ui.post(() -> { loadCatalog(); refreshList(); });
                }
            } catch (Exception ignored) {}
            try {
                JSONObject rel = new JSONObject(fetch("https://api.github.com/repos/" + REPO + "/releases/latest"));
                String tag = rel.optString("tag_name");
                JSONArray assets = rel.optJSONArray("assets");
                String url = null;
                if (assets != null) for (int i = 0; i < assets.length(); i++) {
                    JSONObject a = assets.getJSONObject(i);
                    if (a.optString("name").endsWith(".apk")) url = a.optString("browser_download_url");
                }
                final String apkUrl = url;
                ui.post(() -> {
                    if (!tag.isEmpty() && apkUrl != null && compareVersions(tag, versionName()) > 0) {
                        new AlertDialog.Builder(this).setTitle("Update " + tag)
                            .setMessage("A new version is ready. It downloads and installs from inside the app.")
                            .setPositiveButton("Update", (d, w) -> downloadApk(apkUrl))
                            .setNegativeButton("Later", null).show();
                    } else if (loud) toast("You're on the latest version ✓");
                });
            } catch (Exception e) {
                if (loud) ui.post(() -> toast("No update found yet"));
            }
        });
    }

    private void downloadApk(String url) {
        try {
            DownloadManager dm = (DownloadManager) getSystemService(Context.DOWNLOAD_SERVICE);
            DownloadManager.Request req = new DownloadManager.Request(Uri.parse(url));
            req.setTitle("Mady Music Player update");
            req.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            req.setDestinationInExternalFilesDir(this, Environment.DIRECTORY_DOWNLOADS, "MadyMusicPlayer.apk");
            dm.enqueue(req);
            toast("Downloading update… tap the notification to install");
        } catch (Exception e) { toast("Download failed"); }
    }
}
