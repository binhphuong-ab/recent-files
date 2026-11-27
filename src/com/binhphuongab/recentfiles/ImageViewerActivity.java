package com.binhphuongab.recentfiles;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.ImageDecoder;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.graphics.drawable.AnimatedImageDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.text.TextUtils;
import android.util.LruCache;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Full-screen photo viewer inside Recent Files: pinch / double-tap zoom, swipe sideways through
 * the photos of the list you came from, swipe down or Back to close, tap to hide the bars.
 * Animated GIF / WebP / HEIF play. Decoding is downsampled to ~2× the screen so 50 MP photos
 * stay light, and the neighbours are decoded ahead so paging is instant.
 */
public class ImageViewerActivity extends Activity {

    /** One photo: file + the "17:14 · 5.2 MB · DCIM/Camera" line shown under it. */
    static final class Entry {
        final File file; final String info;
        Entry(File file, String info) { this.file = file; this.info = info; }
    }

    // The list can hold thousands of photos — too big for Intent extras (1 MB binder limit),
    // so it is handed over in memory. If the process was killed, the single-file extra remains.
    private static List<Entry> pending = new ArrayList<>();
    private static final String EXTRA_INDEX = "index", EXTRA_PATH = "path", EXTRA_INFO = "info";

    static void open(Context c, List<Entry> list, int index) {
        pending = list;
        Entry e = list.get(index);
        c.startActivity(new Intent(c, ImageViewerActivity.class).putExtra(EXTRA_INDEX, index)
                .putExtra(EXTRA_PATH, e.file.getAbsolutePath()).putExtra(EXTRA_INFO, e.info));
    }

    private List<Entry> entries;
    private int index;
    private ZoomImageView image;
    private TextView title, counter, info, error;
    private LinearLayout topBar;
    private boolean barsShown = true;
    private int generation;
    private final ExecutorService decodeIo = Executors.newFixedThreadPool(2);
    private final LruCache<String, Drawable> decoded = new LruCache<>(5);   // current ± neighbours

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        index = getIntent().getIntExtra(EXTRA_INDEX, 0);
        String path = getIntent().getStringExtra(EXTRA_PATH);
        if (index < pending.size() && pending.get(index).file.getAbsolutePath().equals(path)) {
            entries = pending;
        } else {                                           // process was recreated: just this photo
            entries = new ArrayList<>();
            entries.add(new Entry(new File(path), getIntent().getStringExtra(EXTRA_INFO)));
            index = 0;
        }
        buildUi();
        show(index);
    }

    @Override protected void onDestroy() {
        decodeIo.shutdownNow();
        stopAnimation();
        super.onDestroy();
    }

    @Override protected void onPause() { super.onPause(); stopAnimation(); }

    @Override protected void onResume() {
        super.onResume();
        if (image.getDrawable() instanceof AnimatedImageDrawable) ((AnimatedImageDrawable) image.getDrawable()).start();
    }

    // ── UI ───────────────────────────────────────────────────────────────────────────────────
    private void buildUi() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        image = new ZoomImageView(this);
        image.setListener(new ZoomImageView.Listener() {
            @Override public void onPage(int dir) { page(dir); }
            @Override public void onTap() { setBars(!barsShown); }
            @Override public void onDismiss() { finish(); }
        });
        root.addView(image, new FrameLayout.LayoutParams(-1, -1));

        error = text("", 15, 0xFF8A9099);
        error.setGravity(Gravity.CENTER);
        error.setVisibility(View.GONE);
        root.addView(error, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER));

        topBar = new LinearLayout(this);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xCC000000, 0x00000000}));
        TextView back = text("←", 24, Color.WHITE);
        back.setPadding(dp(16), dp(12), dp(12), dp(12));
        back.setOnClickListener(v -> finish());
        topBar.addView(back);
        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        title = text("", 15, Color.WHITE);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        counter = text("", 12, 0xFFB0B5BC);
        titles.addView(title);
        titles.addView(counter);
        topBar.addView(titles, new LinearLayout.LayoutParams(0, -2, 1));
        topBar.addView(barButton("Chia sẻ", v -> share()));
        topBar.addView(barButton("Mở bằng…", v -> openWith()));
        root.addView(topBar, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));

        info = text("", 13, 0xFFD0D4DA);
        info.setGravity(Gravity.CENTER);
        info.setPadding(dp(16), dp(28), dp(16), dp(14));
        info.setBackground(new GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP,
                new int[]{0xCC000000, 0x00000000}));
        root.addView(info, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));

        // Edge to edge: the picture uses the whole screen, the bars stay clear of system bars.
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            Insets b = insets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            topBar.setPadding(b.left, b.top, b.right + dp(6), 0);
            info.setPadding(b.left + dp(16), dp(28), b.right + dp(16), b.bottom + dp(14));
            return WindowInsets.CONSUMED;
        });
        setContentView(root);
        getWindow().getInsetsController().setSystemBarsBehavior(
                WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
    }

    private TextView barButton(String label, View.OnClickListener l) {
        TextView b = text(label, 14, Color.WHITE);
        b.setPadding(dp(12), dp(12), dp(12), dp(12));
        b.setOnClickListener(l);
        return b;
    }

    /** Tap: hide/show our bars together with the status and navigation bars. */
    private void setBars(boolean shown) {
        barsShown = shown;
        float a = shown ? 1f : 0f;
        topBar.animate().alpha(a).setDuration(150).withEndAction(() -> topBar.setVisibility(shown ? View.VISIBLE : View.INVISIBLE)).start();
        info.animate().alpha(a).setDuration(150).withEndAction(() -> info.setVisibility(shown ? View.VISIBLE : View.INVISIBLE)).start();
        if (shown) { topBar.setVisibility(View.VISIBLE); info.setVisibility(View.VISIBLE); }
        WindowInsetsController c = getWindow().getInsetsController();
        if (shown) c.show(WindowInsets.Type.systemBars()); else c.hide(WindowInsets.Type.systemBars());
    }

    // ── paging + decoding ────────────────────────────────────────────────────────────────────
    private void page(int dir) {
        int next = index + dir;
        if (next < 0 || next >= entries.size()) return;
        index = next;
        image.setTranslationX(dir * dp(60));
        image.setAlpha(0.4f);
        image.animate().translationX(0).alpha(1f).setDuration(160).start();
        show(index);
    }

    private void show(int i) {
        Entry e = entries.get(i);
        title.setText(e.file.getName());
        counter.setText((i + 1) + " / " + entries.size());
        info.setText(e.info != null ? e.info : "");
        error.setVisibility(View.GONE);
        stopAnimation();
        final int gen = ++generation;
        Drawable ready = decoded.get(e.file.getPath());
        if (ready != null) {
            setPicture(ready);
        } else {
            image.setImageDrawable(null);
            decodeIo.execute(() -> {
                Drawable d = decode(e.file);
                runOnUiThread(() -> {
                    if (d != null) decoded.put(e.file.getPath(), d);
                    if (gen != generation || isFinishing()) return;
                    if (d != null) setPicture(d);
                    else { error.setText("Không mở được ảnh này"); error.setVisibility(View.VISIBLE); }
                });
            });
        }
        prefetch(i + 1);
        prefetch(i - 1);
    }

    private void prefetch(int i) {
        if (i < 0 || i >= entries.size()) return;
        File f = entries.get(i).file;
        if (decoded.get(f.getPath()) != null) return;
        decodeIo.execute(() -> {
            Drawable d = decode(f);
            if (d != null) runOnUiThread(() -> decoded.put(f.getPath(), d));
        });
    }

    private void setPicture(Drawable d) {
        image.setImageDrawable(d);
        if (d instanceof AnimatedImageDrawable) ((AnimatedImageDrawable) d).start();
    }

    private void stopAnimation() {
        if (image != null && image.getDrawable() instanceof AnimatedImageDrawable) {
            ((AnimatedImageDrawable) image.getDrawable()).stop();
        }
    }

    /** ImageDecoder: applies EXIF rotation, handles HEIF/AVIF/WebP, returns animated drawables. */
    private Drawable decode(File f) {
        int limit = Math.min(4096, 2 * Math.max(getResources().getDisplayMetrics().widthPixels,
                getResources().getDisplayMetrics().heightPixels));
        try {
            return ImageDecoder.decodeDrawable(ImageDecoder.createSource(f), (decoder, imgInfo, src) -> {
                int w = imgInfo.getSize().getWidth(), h = imgInfo.getSize().getHeight(), sample = 1;
                while (Math.max(w, h) / sample > limit) sample *= 2;
                decoder.setTargetSampleSize(sample);
            });
        } catch (Exception | OutOfMemoryError e) {
            return null;
        }
    }

    // ── actions ──────────────────────────────────────────────────────────────────────────────
    private Intent withFile(Intent i, File f) {
        Uri uri = FilesProvider.uriFor(f);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        i.setClipData(ClipData.newRawUri(f.getName(), uri));
        return i;
    }

    private void share() {
        File f = entries.get(index).file;
        Intent send = withFile(new Intent(Intent.ACTION_SEND).setType(FilesProvider.mimeFor(f.getName()))
                .putExtra(Intent.EXTRA_STREAM, FilesProvider.uriFor(f)), f);
        startActivity(Intent.createChooser(send, "Chia sẻ"));
    }

    private void openWith() {
        File f = entries.get(index).file;
        Intent view = withFile(new Intent(Intent.ACTION_VIEW)
                .setDataAndType(FilesProvider.uriFor(f), FilesProvider.mimeFor(f.getName())), f);
        try {
            startActivity(Intent.createChooser(view, "Mở bằng"));
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, "Không có app nào mở được ảnh này", Toast.LENGTH_SHORT).show();
        }
    }

    // ── helpers ──────────────────────────────────────────────────────────────────────────────
    private TextView text(String s, int sp, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        t.setTypeface(Typeface.DEFAULT);
        return t;
    }

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }
}
