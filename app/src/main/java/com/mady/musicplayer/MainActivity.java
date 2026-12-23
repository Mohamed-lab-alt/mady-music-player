package com.mady.musicplayer;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.DownloadManager;
import android.content.BroadcastReceiver;
import android.content.ContentUris;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.audiofx.AudioEffect;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

public class MainActivity extends Activity {
    private static final String REPO = "Mohamed-lab-alt/mady-music-player";
    private static final String[] CATS = {"All", "Murder Drones", "Fan Songs", "Miku", "Teto", "Local", "Favorites", "Hidden"};
    private static final int[] ACCENTS = {0xFFB537F2, 0xFF39C5BB, 0xFFFF6B9D, 0xFFFFD23F, 0xFF7C3AED};
    private static final String[] THEME_NAMES = {"Uzi Purple", "Miku Teal", "Teto Pink", "N Yellow", "Solver Violet"};

    private SharedPreferences prefs;
    private final List<PlayerEngine.Track> catalog = new ArrayList<>();
    private final List<PlayerEngine.Track> localTracks = new ArrayList<>();
    private final List<PlayerEngine.Track> shown = new ArrayList<>();
    private String category = "All";
    private String search = "";
    private ListView list;
    private ArrayAdapter<PlayerEngine.Track> adapter;
    private TextView nowTitle, nowArtist, timeLabel, countLabel;
    private Button playBtn, shuffleBtn, repeatBtn, favBtn;
    private SeekBar seek;
    private LinearLayout root;
    private ImageView bgImage;
    private boolean seeking = false;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private long updateDownloadId = -1;
    private Runnable sleepRunnable;

    private int accent() { return ACCENTS[prefs.getInt("theme", 0) % ACCENTS.length]; }
    private int thresholdSec() { return prefs.getInt("threshold", 30); }
    private Set<String> favorites() { return new HashSet<>(prefs.getStringSet("favorites", new HashSet<>())); }

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        prefs = getSharedPreferences("player", MODE_PRIVATE);
        buildUi();
        loadCatalog();
        requestPermissionsIfNeeded();
        scanLocal();
        refreshList();
        PlayerEngine.get().listener = () -> runOnUiThread(this::refreshPlayerBar);
        tick();
        checkForUpdates(false);
    }

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }
    private GradientDrawable rounded(int color, int radius) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color); g.setCornerRadius(dp(radius)); return g;
    }
    private TextView text(String s, int size, int color, boolean bold) {
        TextView t = new TextView(this); t.setText(s); t.setTextSize(size); t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD); return t;
    }
    private Button chip(String label) {
        Button b = new Button(this); b.setText(label); b.setTextSize(13); b.setAllCaps(false);
        b.setTextColor(Color.WHITE); b.setPadding(dp(14), dp(6), dp(14), dp(6));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.setMargins(dp(4), dp(4), dp(4), dp(4)); b.setLayoutParams(lp);
        return b;
    }

    private void buildUi() {
        FrameLayout frame = new FrameLayout(this);
        bgImage = new ImageView(this); bgImage.setScaleType(ImageView.ScaleType.CENTER_CROP);
        bgImage.setAlpha(0.35f);
        frame.addView(bgImage, new FrameLayout.LayoutParams(-1, -1));
        root = new LinearLayout(this); root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(14), dp(16), dp(10));
        frame.addView(root, new FrameLayout.LayoutParams(-1, -1));
        applyBackground();

        LinearLayout header = new LinearLayout(this); header.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout titles = new LinearLayout(this); titles.setOrientation(LinearLayout.VERTICAL);
        titles.addView(text("MADY MUSIC PLAYER", 24, Color.WHITE, true));
        titles.addView(text("Murder Drones • Fan Songs • Miku • Teto • Your files", 12, 0xFFC4B5FD, false));
        header.addView(titles, new LinearLayout.LayoutParams(0, -2, 1));
        Button settings = chip("⚙ Customize");
        settings.setBackground(rounded(0xFF2A1450, 18));
        settings.setOnClickListener(v -> showSettings());
        header.addView(settings);
        root.addView(header);

        EditText searchBox = new EditText(this);
        searchBox.setHint("Search songs, artists, your files…");
        searchBox.setHintTextColor(0xFF9F8FC7); searchBox.setTextColor(Color.WHITE);
        searchBox.setBackground(rounded(0xCC1B0B33, 18)); searchBox.setPadding(dp(16), dp(10), dp(16), dp(10));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-1, -2);
        slp.setMargins(0, dp(12), 0, dp(6)); searchBox.setLayoutParams(slp);
        searchBox.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            public void onTextChanged(CharSequence s, int a, int b, int c) { search = s.toString().toLowerCase(Locale.ROOT); refreshList(); }
            public void afterTextChanged(Editable s) {}
        });
        root.addView(searchBox);

        HorizontalScrollView scroll = new HorizontalScrollView(this);
        scroll.setHorizontalScrollBarEnabled(false);
        LinearLayout chips = new LinearLayout(this);
        for (String c : CATS) {
            Button b = chip(c.equals("Hidden") ? "🙈 Hidden" : c);
            b.setTag(c);
            b.setOnClickListener(v -> { category = c; styleChips(chips); refreshList(); });
            chips.addView(b);
        }
        styleChips(chips);
        scroll.addView(chips);
        root.addView(scroll);

        countLabel = text("", 12, 0xFF9F8FC7, false);
        root.addView(countLabel);

        list = new ListView(this); list.setDivider(null); list.setDividerHeight(dp(6));
        adapter = new ArrayAdapter<PlayerEngine.Track>(this, 0, shown) {
            @Override public View getView(int pos, View convert, ViewGroup parent) {
                PlayerEngine.Track t = getItem(pos);
                LinearLayout row = new LinearLayout(MainActivity.this);
                row.setOrientation(LinearLayout.HORIZONTAL); row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(dp(12), dp(10), dp(12), dp(10));
                boolean current = PlayerEngine.get().current() != null
                    && PlayerEngine.get().current().key().equals(t.key());
                row.setBackground(rounded(current ? accent() : 0xCC1B0B33, 16));
                TextView icon = text(t.local ? "🎵" : iconFor(t.category), 20, Color.WHITE, false);
                icon.setGravity(Gravity.CENTER);
                row.addView(icon, new LinearLayout.LayoutParams(dp(42), dp(42)));
                LinearLayout col = new LinearLayout(MainActivity.this);
                col.setOrientation(LinearLayout.VERTICAL);
                TextView title = text(t.title, 15, Color.WHITE, true); title.setMaxLines(1);
                String sub = t.artist + "  •  " + t.category
                    + (t.local ? "  •  " + fmt((int) t.durationMs) : "  •  YouTube")
                    + (favorites().contains(t.key()) ? "  ❤" : "");
                TextView subView = text(sub, 12, current ? Color.WHITE : 0xFFC4B5FD, false);
                subView.setMaxLines(1);
                col.addView(title); col.addView(subView);
                row.addView(col, new LinearLayout.LayoutParams(0, -2, 1));
                row.addView(text(t.local ? "▶" : "↗", 18, Color.WHITE, true));
                return row;
            }
        };
        list.setAdapter(adapter);
        list.setOnItemClickListener((p, v, pos, id) -> onTrackTap(shown.get(pos)));
        list.setOnItemLongClickListener((p, v, pos, id) -> { toggleFavorite(shown.get(pos)); return true; });
        root.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));

        root.addView(buildPlayerBar());
        setContentView(frame);
        loadCustomBackground();
    }

    private String iconFor(String cat) {
        switch (cat) {
            case "Miku": return "🎤"; case "Teto": return "🥖";
            case "Murder Drones": return "🪽"; case "Fan Songs": return "⭐";
            default: return "♪";
        }
    }
    private void styleChips(LinearLayout chips) {
        for (int i = 0; i < chips.getChildCount(); i++) {
            Button b = (Button) chips.getChildAt(i);
            boolean active = category.equals(b.getTag());
            b.setBackground(rounded(active ? accent() : 0xFF2A1450, 18));
        }
    }
    private void applyBackground() {
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
            new int[]{0xD90B0614, 0xCC1B0B33, 0xD90B0614});
        root.setBackground(g);
    }
    private void loadCustomBackground() {
        String path = prefs.getString("bg_path", null);
        if (path == null) return;
        try {
            Bitmap bmp = BitmapFactory.decodeFile(path);
            if (bmp != null) bgImage.setImageBitmap(bmp);
        } catch (Exception ignored) {}
    }

    private LinearLayout buildPlayerBar() {
        LinearLayout bar = new LinearLayout(this); bar.setOrientation(LinearLayout.VERTICAL);
        bar.setPadding(dp(14), dp(10), dp(14), dp(10));
        bar.setBackground(rounded(0xE61B0B33, 20));
        nowTitle = text("Nothing playing", 15, Color.WHITE, true); nowTitle.setMaxLines(1);
        nowArtist = text("Pick a local file, or open a catalog song on YouTube", 12, 0xFFC4B5FD, false);
        bar.addView(nowTitle); bar.addView(nowArtist);
        seek = new SeekBar(this);
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                if (fromUser) timeLabel.setText(fmt(p) + " / " + fmt(s.getMax()));
            }
            public void onStartTrackingTouch(SeekBar s) { seeking = true; }
            public void onStopTrackingTouch(SeekBar s) { seeking = false; PlayerEngine.get().seek(s.getProgress()); }
        });
        bar.addView(seek);
        timeLabel = text("0:00 / 0:00", 11, 0xFF9F8FC7, false);
        bar.addView(timeLabel);
        LinearLayout controls = new LinearLayout(this); controls.setGravity(Gravity.CENTER);
        shuffleBtn = chip("🔀"); shuffleBtn.setOnClickListener(v -> {
            PlayerEngine e = PlayerEngine.get(); e.shuffle = !e.shuffle; refreshPlayerBar(); });
        Button prev = chip("⏮"); prev.setOnClickListener(v -> PlayerEngine.get().prev(this));
        playBtn = chip("▶"); playBtn.setTextSize(20);
        playBtn.setOnClickListener(v -> PlayerEngine.get().toggle(this));
        Button next = chip("⏭"); next.setOnClickListener(v -> PlayerEngine.get().next(this, false));
        repeatBtn = chip("🔁"); repeatBtn.setOnClickListener(v -> {
            PlayerEngine e = PlayerEngine.get(); e.repeat = (e.repeat + 1) % 3; refreshPlayerBar(); });
        favBtn = chip("♡"); favBtn.setOnClickListener(v -> {
            PlayerEngine.Track t = PlayerEngine.get().current(); if (t != null) toggleFavorite(t); });
        for (Button b : new Button[]{shuffleBtn, prev, playBtn, next, repeatBtn, favBtn}) controls.addView(b);
        bar.addView(controls);
        return bar;
    }

    private String fmt(int ms) {
        int s = Math.max(0, ms / 1000);
        return String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60);
    }
    private void tick() {
        handler.postDelayed(() -> {
            PlayerEngine e = PlayerEngine.get();
            if (!seeking && e.current() != null) {
                seek.setMax(Math.max(1, e.duration()));
                seek.setProgress(e.position());
                timeLabel.setText(fmt(e.position()) + " / " + fmt(e.duration()));
            }
            tick();
        }, 500);
    }
    private void refreshPlayerBar() {
        PlayerEngine e = PlayerEngine.get();
        PlayerEngine.Track t = e.current();
        nowTitle.setText(t == null ? "Nothing playing" : t.title);
        nowArtist.setText(t == null ? "Pick a local file, or open a catalog song on YouTube" : t.artist);
        playBtn.setText(e.isPlaying() ? "⏸" : "▶");
        playBtn.setBackground(rounded(accent(), 22));
        shuffleBtn.setBackground(rounded(e.shuffle ? accent() : 0xFF2A1450, 18));
        repeatBtn.setText(e.repeat == 2 ? "🔂" : "🔁");
        repeatBtn.setBackground(rounded(e.repeat > 0 ? accent() : 0xFF2A1450, 18));
        favBtn.setText(t != null && favorites().contains(t.key()) ? "❤" : "♡");
        favBtn.setBackground(rounded(0xFF2A1450, 18));
        shuffleBtn.setBackground(rounded(e.shuffle ? accent() : 0xFF2A1450, 18));
        adapter.notifyDataSetChanged();
    }

    private void onTrackTap(PlayerEngine.Track t) {
        if (t.local) {
            List<PlayerEngine.Track> locals = new ArrayList<>();
            for (PlayerEngine.Track x : shown) if (x.local) locals.add(x);
            PlayerEngine.get().playQueue(this, locals, Math.max(0, locals.indexOf(t)));
            refreshPlayerBar();
        } else {
            try {
                String url = "https://www.youtube.com/results?search_query=" + URLEncoder.encode(t.query, "UTF-8");
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
            } catch (Exception e) { toast("Could not open YouTube"); }
        }
    }
    private void toggleFavorite(PlayerEngine.Track t) {
        Set<String> favs = favorites();
        if (favs.contains(t.key())) { favs.remove(t.key()); toast("Removed from favorites"); }
        else { favs.add(t.key()); toast("Added to favorites ❤"); }
        prefs.edit().putStringSet("favorites", favs).apply();
        refreshList(); refreshPlayerBar();
    }
    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }

    private void refreshList() {
        shown.clear();
        Set<String> favs = favorites();
        List<PlayerEngine.Track> all = new ArrayList<>();
        all.addAll(catalog); all.addAll(localTracks);
        for (PlayerEngine.Track t : all) {
            boolean hidden = t.local && t.durationMs > 0 && t.durationMs < thresholdSec() * 1000L;
            boolean inCat;
            switch (category) {
                case "All": inCat = !hidden; break;
                case "Local": inCat = t.local && !hidden; break;
                case "Hidden": inCat = hidden; break;
                case "Favorites": inCat = favs.contains(t.key()) && !hidden; break;
                default: inCat = !t.local && t.category.equals(category); break;
            }
            if (!inCat) continue;
            if (!search.isEmpty()
                && !(t.title + " " + t.artist + " " + t.category).toLowerCase(Locale.ROOT).contains(search)) continue;
            shown.add(t);
        }
        countLabel.setText(shown.size() + " tracks"
            + (category.equals("Hidden") ? "  •  shorter than " + thresholdSec() + "s live here, hidden everywhere else" : "")
            + "  •  long-press = favorite");
        adapter.notifyDataSetChanged();
    }

    private void loadCatalog() {
        catalog.clear();
        String json = null;
        try {
            File cached = new File(getFilesDir(), "catalog.json");
            if (cached.exists()) json = readAll(new FileInputStream(cached));
            else json = readAll(getAssets().open("catalog.json"));
        } catch (Exception ignored) {}
        if (json == null) return;
        try {
            JSONArray arr = new JSONArray(json);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                PlayerEngine.Track t = new PlayerEngine.Track();
                t.title = o.optString("title"); t.artist = o.optString("artist");
                t.category = o.optString("category"); t.query = o.optString("query", t.title);
                t.local = false;
                catalog.add(t);
            }
        } catch (Exception ignored) {}
    }
    private String readAll(InputStream in) throws Exception {
        BufferedReader r = new BufferedReader(new InputStreamReader(in, "UTF-8"));
        StringBuilder sb = new StringBuilder(); String line;
        while ((line = r.readLine()) != null) sb.append(line);
        r.close(); return sb.toString();
    }

    private void requestPermissionsIfNeeded() {
        List<String> need = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 33) {
            if (checkSelfPermission(Manifest.permission.READ_MEDIA_AUDIO) != PackageManager.PERMISSION_GRANTED)
                need.add(Manifest.permission.READ_MEDIA_AUDIO);
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
                need.add(Manifest.permission.POST_NOTIFICATIONS);
        } else if (checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            need.add(Manifest.permission.READ_EXTERNAL_STORAGE);
        }
        if (!need.isEmpty()) requestPermissions(need.toArray(new String[0]), 7);
    }
    @Override public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        super.onRequestPermissionsResult(code, perms, results);
        scanLocal(); refreshList();
    }

    private void scanLocal() {
        localTracks.clear();
        Uri uri = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI;
        String[] cols = {MediaStore.Audio.Media._ID, MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST, MediaStore.Audio.Media.DURATION};
        try (Cursor c = getContentResolver().query(uri, cols,
                MediaStore.Audio.Media.IS_MUSIC + "!=0 OR " + MediaStore.Audio.Media.DURATION + ">0",
                null, MediaStore.Audio.Media.TITLE + " ASC")) {
            if (c == null) return;
            while (c.moveToNext()) {
                PlayerEngine.Track t = new PlayerEngine.Track();
                long id = c.getLong(0);
                t.title = c.getString(1) == null ? "Unknown" : c.getString(1);
                t.artist = c.getString(2) == null ? "Your file" : c.getString(2);
                t.durationMs = c.getLong(3);
                t.category = "Local"; t.local = true;
                t.uri = ContentUris.withAppendedId(uri, id);
                localTracks.add(t);
            }
        } catch (Exception ignored) {}
    }

    private void showSettings() {
        String[] items = {
            "🎨 Theme: " + THEME_NAMES[prefs.getInt("theme", 0) % THEME_NAMES.length],
            "🖼 Set background image",
            "🙈 Hidden threshold: under " + thresholdSec() + " seconds",
            "⏩ Playback speed: " + PlayerEngine.get().speed + "x",
            "🎚 Equalizer",
            "🌙 Sleep timer",
            "🔄 Update song catalog (no APK needed)",
            "⬆ Check app update (in-app)",
            "ℹ About / version " + versionName()
        };
        new AlertDialog.Builder(this).setTitle("Customize").setItems(items, (d, which) -> {
            switch (which) {
                case 0:
                    new AlertDialog.Builder(this).setTitle("Theme").setItems(THEME_NAMES, (dd, w) -> {
                        prefs.edit().putInt("theme", w).apply(); recreate();
                    }).show(); break;
                case 1:
                    Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                    pick.setType("image/*"); pick.addCategory(Intent.CATEGORY_OPENABLE);
                    startActivityForResult(pick, 21); break;
                case 2:
                    String[] opts = {"Under 10 seconds", "Under 30 seconds", "Under 60 seconds"};
                    new AlertDialog.Builder(this).setTitle("Hide short tracks").setItems(opts, (dd, w) -> {
                        prefs.edit().putInt("threshold", new int[]{10, 30, 60}[w]).apply();
                        refreshList(); toast("Hidden folder updated");
                    }).show(); break;
                case 3:
                    String[] speeds = {"0.75x", "1x", "1.25x", "1.5x", "2x"};
                    new AlertDialog.Builder(this).setTitle("Speed").setItems(speeds, (dd, w) -> {
                        PlayerEngine.get().setSpeed(new float[]{0.75f, 1f, 1.25f, 1.5f, 2f}[w]);
                    }).show(); break;
                case 4:
                    try {
                        Intent eq = new Intent(AudioEffect.ACTION_DISPLAY_AUDIO_EFFECT_CONTROL_PANEL);
                        eq.putExtra(AudioEffect.EXTRA_AUDIO_SESSION, PlayerEngine.get().sessionId());
                        eq.putExtra(AudioEffect.EXTRA_PACKAGE_NAME, getPackageName());
                        startActivityForResult(eq, 22);
                    } catch (Exception e) { toast("No equalizer on this phone"); } break;
                case 5:
                    String[] mins = {"Off", "5 minutes", "15 minutes", "30 minutes", "60 minutes"};
                    new AlertDialog.Builder(this).setTitle("Sleep timer").setItems(mins, (dd, w) -> {
                        int m = new int[]{0, 5, 15, 30, 60}[w];
                        if (sleepRunnable != null) handler.removeCallbacks(sleepRunnable);
                        if (m > 0) {
                            sleepRunnable = () -> PlayerEngine.get().pause(this);
                            handler.postDelayed(sleepRunnable, m * 60000L);
                            toast("Music stops in " + m + " minutes 🌙");
                        }
                    }).show(); break;
                case 6: updateCatalog(); break;
                case 7: checkForUpdates(true); break;
                case 8:
                    new AlertDialog.Builder(this).setTitle("Mady Music Player")
                        .setMessage("Version " + versionName() + "\n\nMurder Drones + fan songs + Miku (157) + Teto (77) catalog opening on YouTube, your own local files with a real player, hidden short-track folder, themes, custom background, notification pop-out controls, sleep timer, equalizer, speed, shuffle/repeat/favorites.\n\nCatalog updates download inside the app. App updates check GitHub releases and install from inside the app — no hunting for APK files.")
                        .setPositiveButton("OK", null).show(); break;
            }
        }).show();
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == 21 && result == RESULT_OK && data != null && data.getData() != null) {
            try {
                InputStream in = getContentResolver().openInputStream(data.getData());
                File out = new File(getFilesDir(), "background.jpg");
                FileOutputStream fos = new FileOutputStream(out);
                byte[] buf = new byte[8192]; int n;
                while ((n = in.read(buf)) > 0) fos.write(buf, 0, n);
                fos.close(); in.close();
                prefs.edit().putString("bg_path", out.getAbsolutePath()).apply();
                loadCustomBackground(); toast("Background set 🖼");
            } catch (Exception e) { toast("Could not set background"); }
        }
    }

    private String versionName() {
        try { return getPackageManager().getPackageInfo(getPackageName(), 0).versionName; }
        catch (Exception e) { return "1.0.0"; }
    }
    private String fetch(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(10000); c.setReadTimeout(15000);
        c.setRequestProperty("User-Agent", "MadyMusicPlayer");
        c.setRequestProperty("Accept", "application/vnd.github+json");
        return readAll(c.getInputStream());
    }
    private void updateCatalog() {
        toast("Updating catalog…");
        new Thread(() -> {
            try {
                String json = fetch("https://raw.githubusercontent.com/" + REPO + "/main/catalog.json");
                new JSONArray(json); // validate
                FileOutputStream fos = new FileOutputStream(new File(getFilesDir(), "catalog.json"));
                fos.write(json.getBytes("UTF-8")); fos.close();
                runOnUiThread(() -> { loadCatalog(); refreshList(); toast("Catalog updated ✓ no APK needed"); });
            } catch (Exception e) {
                runOnUiThread(() -> toast("Catalog update failed — check internet"));
            }
        }).start();
    }
    private int compareVersions(String a, String b) {
        String[] x = a.replace("v", "").split("\\."), y = b.replace("v", "").split("\\.");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            int xi = i < x.length ? Integer.parseInt(x[i].replaceAll("[^0-9]", "0")) : 0;
            int yi = i < y.length ? Integer.parseInt(y[i].replaceAll("[^0-9]", "0")) : 0;
            if (xi != yi) return xi - yi;
        }
        return 0;
    }
    private void checkForUpdates(boolean loud) {
        new Thread(() -> {
            try {
                JSONObject rel = new JSONObject(fetch("https://api.github.com/repos/" + REPO + "/releases/latest"));
                String tag = rel.optString("tag_name", "");
                String apkUrl = null;
                JSONArray assets = rel.optJSONArray("assets");
                if (assets != null) for (int i = 0; i < assets.length(); i++) {
                    JSONObject a = assets.getJSONObject(i);
                    if (a.optString("name").endsWith(".apk")) apkUrl = a.optString("browser_download_url");
                }
                final String url = apkUrl;
                runOnUiThread(() -> {
                    if (!tag.isEmpty() && url != null && compareVersions(tag, versionName()) > 0) {
                        new AlertDialog.Builder(this).setTitle("Update available " + tag)
                            .setMessage("A new version is ready. It downloads and installs from inside the app — no manual APK hunting.")
                            .setPositiveButton("Update now", (d, w) -> downloadUpdate(url))
                            .setNegativeButton("Later", null).show();
                    } else if (loud) toast("You're on the latest version ✓");
                });
            } catch (Exception e) {
                if (loud) runOnUiThread(() -> toast("Update check failed — check internet"));
            }
        }).start();
    }
    private void downloadUpdate(String url) {
        if (Build.VERSION.SDK_INT >= 26 && !getPackageManager().canRequestPackageInstalls()) {
            toast("Allow installs from this app, then tap update again");
            startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:" + getPackageName())));
            return;
        }
        DownloadManager dm = (DownloadManager) getSystemService(DOWNLOAD_SERVICE);
        DownloadManager.Request req = new DownloadManager.Request(Uri.parse(url));
        req.setTitle("Mady Music Player update");
        req.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
        req.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, "MadyMusicPlayer-update.apk");
        updateDownloadId = dm.enqueue(req);
        toast("Downloading update inside the app…");
        BroadcastReceiver receiver = new BroadcastReceiver() {
            @Override public void onReceive(Context ctx, Intent intent) {
                long id = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1);
                if (id != updateDownloadId) return;
                unregisterReceiver(this);
                Uri apk = dm.getUriForDownloadedFile(id);
                if (apk == null) { toast("Download failed"); return; }
                Intent install = new Intent(Intent.ACTION_VIEW);
                install.setDataAndType(apk, "application/vnd.android.package-archive");
                install.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(install);
            }
        };
        IntentFilter filter = new IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(receiver, filter, RECEIVER_EXPORTED);
        else registerReceiver(receiver, filter);
    }
}
