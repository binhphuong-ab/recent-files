package com.binhphuongab.recentfiles;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentUris;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.LruCache;
import android.util.Size;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.text.NumberFormat;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Every document, photo, video and audio file on the phone, newest first, one tap to narrow by
 * type (.md, .pdf, photos, videos, audio, .html, .docx…)
 * and a search box over file names. Launched from the home screen it opens the tapped file in its
 * default app; launched as GET_CONTENT (the system picker's "Browse files in other apps" row) it
 * hands the tapped file back to the app that asked.
 */
public class MainActivity extends Activity {

    // ── file types ───────────────────────────────────────────────────────────────────────────
    /**
     * A chip. Document kinds match by extension; media kinds match by MediaStore media type or
     * MIME prefix, so every format counts (heic, avif, webp, gif, mkv, 3gp, m4a, amr, opus…).
     */
    private static final class Kind {
        final String label; final String[] exts; final int color; final int mediaType; final String mimePrefix;
        Kind(String label, int color, String... exts) { this(label, color, 0, null, exts); }
        Kind(String label, int color, int mediaType, String mimePrefix, String... exts) {
            this.label = label; this.color = color; this.mediaType = mediaType; this.mimePrefix = mimePrefix; this.exts = exts;
        }
        boolean isMedia() { return mediaType != 0; }
    }
    private static final int MT_IMAGE = MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE,
            MT_AUDIO = MediaStore.Files.FileColumns.MEDIA_TYPE_AUDIO,
            MT_VIDEO = MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO;
    private static final Kind ALL = new Kind("Tất cả", 0);
    private static final Kind IMAGE = new Kind("Ảnh", 0xFFB7791F, MT_IMAGE, "image/");
    private static final Kind VIDEO = new Kind("Video", 0xFF9F1239, MT_VIDEO, "video/");
    private static final Kind AUDIO = new Kind("MP3", 0xFF0F766E, MT_AUDIO, "audio/");
    private static final Kind[] KINDS = {
            new Kind("MD", 0xFF1F6B47, "md", "markdown"),
            new Kind("PDF", 0xFFB03A2E, "pdf"),
            IMAGE, VIDEO, AUDIO,
            new Kind("HTML", 0xFFC0612B, "html", "htm", "mhtml"),
            new Kind("DOC/DOCX", 0xFF2B579A, "docx", "doc"),
            new Kind("XLSX", 0xFF4D7C0F, "xlsx", "xls", "csv"),
            new Kind("PPTX", 0xFFB7472A, "pptx", "ppt"),
            new Kind("TXT", 0xFF5B6270, "txt"),
            new Kind("EPUB", 0xFF475569, "epub"),
            new Kind("ZIP", 0xFF7A5C3E, "zip", "rar", "7z"),
            new Kind("APK", 0xFF3B6E52, "apk"),
    };

    private static final class Item {
        final long id; final File file; final String name; final String ext; final long modified; final long size;
        final Kind kind; final String folder; final String mime; final int mediaType;
        Item(long id, File file, String name, long modified, long size, int mediaType, String mime) {
            this.id = id; this.file = file; this.name = name; this.modified = modified; this.size = size;
            this.mediaType = mediaType;
            this.ext = FilesProvider.extOf(name);
            this.kind = kindOf(ext, mediaType, mime);
            this.folder = shortFolder(file.getParent());
            this.mime = mime != null ? mime : FilesProvider.mimeFor(name);
        }
        /** content://media/… for photos, videos and audio — what Gallery / players expect. Null for
         *  documents and for media in .nomedia folders, which aren't in the Images/Video/Audio tables. */
        Uri mediaUri() {
            Uri base = mediaType == MT_IMAGE ? MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                    : mediaType == MT_VIDEO ? MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                    : mediaType == MT_AUDIO ? MediaStore.Audio.Media.EXTERNAL_CONTENT_URI : null;
            return base == null ? null : ContentUris.withAppendedId(base, id);
        }
    }

    // ── colours ──────────────────────────────────────────────────────────────────────────────
    private static final int BG = 0xFF15171C, SURFACE = 0xFF23262D, TEXT = 0xFFE8EAED,
            MUTED = 0xFF8A9099, ACCENT = 0xFF1F6B47, ACCENT_TEXT = 0xFF5CC593;

    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final List<Item> all = new ArrayList<>();
    private final List<Object> rows = new ArrayList<>();     // String = section header, Item = file
    private Kind selected = ALL;
    private String query = "";
    private boolean picking;                                  // launched as GET_CONTENT
    private String wantedMime;                                // GET_CONTENT type filter, e.g. application/pdf

    private LinearLayout root, chipRow;
    private TextView countView, emptyView, permissionBanner;
    private EditText search;
    private final List<TextView> chips = new ArrayList<>();
    private final RowAdapter adapter = new RowAdapter();
    private SharedPreferences prefs;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getSharedPreferences("ui", MODE_PRIVATE);
        Intent in = getIntent();
        picking = Intent.ACTION_GET_CONTENT.equals(in.getAction());
        if (picking && in.getType() != null && !"*/*".equals(in.getType())) wantedMime = in.getType();
        String saved = prefs.getString("kind", ALL.label);
        for (Kind k : KINDS) if (k.label.equals(saved)) selected = k;
        // A caller asking for one of our types (MD Reader → text/markdown) gets that chip preselected
        // but can still switch chips; any other type stays a hard filter.
        if (wantedMime != null) {
            for (Kind k : KINDS) {
                boolean match = k.isMedia()
                        ? wantedMime.toLowerCase(Locale.ROOT).startsWith(k.mimePrefix)   // image/*, video/mp4…
                        : FilesProvider.mimeFor("x." + k.exts[0]).equalsIgnoreCase(wantedMime);
                if (match) {
                    selected = k;
                    wantedMime = null;
                    break;
                }
            }
        }
        buildUi();
    }

    @Override protected void onResume() {
        super.onResume();
        boolean granted = Environment.isExternalStorageManager();
        permissionBanner.setVisibility(granted ? View.GONE : View.VISIBLE);
        if (granted) {
            load();
            getContentResolver().registerContentObserver(MediaStore.Files.getContentUri("external"), true, mediaObserver);
        }
    }

    @Override protected void onPause() {
        super.onPause();
        getContentResolver().unregisterContentObserver(mediaObserver);
        ui.removeCallbacks(reloadSoon);
    }

    @Override protected void onDestroy() { io.shutdownNow(); thumbIo.shutdownNow(); super.onDestroy(); }

    // While visible, follow MediaStore: files added, deleted or renamed by any app (Gallery,
    // Zalo, Dropsync, adb…) show up without reopening. Bursts (a sync of 50 files) are coalesced.
    private final android.os.Handler ui = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable reloadSoon = this::load;
    private final android.database.ContentObserver mediaObserver = new android.database.ContentObserver(ui) {
        @Override public void onChange(boolean selfChange) {
            ui.removeCallbacks(reloadSoon);
            ui.postDelayed(reloadSoon, 700);
        }
    };

    /** The list can be a moment behind the disk; drop a row whose file is already gone. */
    private boolean dropIfGone(Item it) {
        if (it.file.exists()) return false;
        all.remove(it);
        styleChips();
        refresh();
        Toast.makeText(this, "File này không còn nữa (đã bị xoá hoặc di chuyển)", Toast.LENGTH_SHORT).show();
        return true;
    }

    // ── UI ───────────────────────────────────────────────────────────────────────────────────
    private void buildUi() {
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        // Android 15+ draws edge to edge: keep content clear of status bar, nav bar and keyboard.
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            Insets b = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout()
                    | WindowInsets.Type.ime());
            v.setPadding(b.left, b.top, b.right, b.bottom);
            return WindowInsets.CONSUMED;
        });

        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(18), dp(14), dp(18), dp(6));
        TextView title = text(picking ? "Chọn file" : "Recent Files", 24, TEXT);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        countView = text("", 13, MUTED);
        header.addView(countView);
        root.addView(header);

        search = new EditText(this);
        search.setHint("Tìm theo tên file…");
        search.setHintTextColor(MUTED);
        search.setTextColor(TEXT);
        search.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        search.setSingleLine(true);
        search.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        search.setBackground(round(SURFACE, dp(12)));
        search.setPadding(dp(14), dp(10), dp(14), dp(10));
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(Editable s) { query = s.toString().trim(); refresh(); }
        });
        search.setOnEditorActionListener((v, id, e) -> { hideKeyboard(); return true; });
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-1, -2);
        slp.setMargins(dp(14), dp(4), dp(14), dp(8));
        root.addView(search, slp);

        HorizontalScrollView scroller = new HorizontalScrollView(this);
        scroller.setHorizontalScrollBarEnabled(false);
        chipRow = new LinearLayout(this);
        chipRow.setPadding(dp(10), 0, dp(10), dp(6));
        addChip(ALL);
        for (Kind k : KINDS) addChip(k);
        scroller.addView(chipRow);
        root.addView(scroller);

        permissionBanner = text("App cần quyền \"Truy cập tất cả file\" để thấy tài liệu do app khác tải về. "
                + "Bấm vào đây để bật.", 14, TEXT);
        permissionBanner.setBackground(round(0xFF3A2A1E, dp(12)));
        permissionBanner.setPadding(dp(14), dp(12), dp(14), dp(12));
        permissionBanner.setOnClickListener(v -> startActivity(new Intent(
                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:" + getPackageName()))));
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(-1, -2);
        plp.setMargins(dp(14), dp(4), dp(14), dp(8));
        root.addView(permissionBanner, plp);

        ListView list = new ListView(this);
        list.setDivider(null);
        list.setSelector(android.R.color.transparent);
        list.setAdapter(adapter);
        list.setOnItemClickListener((p, v, pos, id) -> {
            Object o = rows.get(pos);
            if (!(o instanceof Item)) return;
            if (deleteMode) trash((Item) o); else onPick((Item) o);
        });
        list.setOnItemLongClickListener((p, v, pos, id) -> {
            Object o = rows.get(pos);
            if (deleteMode) return true;                        // no menu while deleting
            if (o instanceof Item) { showActions((Item) o); return true; }
            return false;
        });
        list.setOnScrollListener(new android.widget.AbsListView.OnScrollListener() {
            @Override public void onScrollStateChanged(android.widget.AbsListView v, int s) { if (s != 0) hideKeyboard(); }
            @Override public void onScroll(android.widget.AbsListView v, int a, int b, int c) {}
        });

        emptyView = text("", 15, MUTED);
        emptyView.setGravity(Gravity.CENTER);
        emptyView.setPadding(dp(30), dp(40), dp(30), dp(40));
        android.widget.FrameLayout frame = new android.widget.FrameLayout(this);
        frame.addView(list, new android.widget.FrameLayout.LayoutParams(-1, -1));
        frame.addView(emptyView, new android.widget.FrameLayout.LayoutParams(-1, -2, Gravity.TOP));
        list.setEmptyView(emptyView);

        undoButton = text("↩  Back", 16, Color.WHITE);
        undoButton.setTypeface(Typeface.DEFAULT_BOLD);
        undoButton.setGravity(Gravity.CENTER);
        undoButton.setPadding(dp(26), dp(13), dp(26), dp(13));
        GradientDrawable ub = round(0xFF2C2F36, dp(26));
        ub.setStroke(dp(2), DELETE_RED);
        undoButton.setBackground(ub);
        undoButton.setElevation(dp(6));
        undoButton.setVisibility(View.GONE);
        undoButton.setOnClickListener(v -> undoLast());
        android.widget.FrameLayout.LayoutParams ulp =
                new android.widget.FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        ulp.bottomMargin = dp(24);
        frame.addView(undoButton, ulp);
        root.addView(frame, new LinearLayout.LayoutParams(-1, 0, 1));

        setContentView(root);
        styleChips();
    }

    private void addChip(Kind k) {
        TextView c = text(k.label, 14, TEXT);
        c.setTag(k);
        c.setPadding(dp(14), dp(7), dp(14), dp(7));
        // Hold a chip 3 s → delete mode. The chip fades green → red while held, so letting go
        // early simply cancels; a scroll of the chip row cancels too (ACTION_CANCEL).
        c.setOnTouchListener((v, e) -> {
            if (picking || deleteMode) return false;
            switch (e.getActionMasked()) {
                case android.view.MotionEvent.ACTION_DOWN: startHold((TextView) v); break;
                case android.view.MotionEvent.ACTION_UP:
                case android.view.MotionEvent.ACTION_CANCEL: cancelHold(); break;
            }
            return false;                                        // keep the normal click working
        });
        c.setOnClickListener(v -> {
            if (holdFired) { holdFired = false; return; }       // the release that ended a 3 s hold
            if (deleteMode) {                                     // any chip tap leaves delete mode
                exitDeleteMode();
                if (v.getTag() == selected) return;
            }
            selected = (Kind) v.getTag();
            if (!picking) prefs.edit().putString("kind", selected.label).apply();   // picker choice is per-call
            styleChips();
            refresh();
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.setMargins(dp(4), 0, dp(4), 0);
        chipRow.addView(c, lp);
        chips.add(c);
    }

    private void styleChips() {
        int[] counts = new int[KINDS.length];
        for (Item it : all) for (int i = 0; i < KINDS.length; i++) if (it.kind == KINDS[i]) counts[i]++;
        for (TextView c : chips) {
            Kind k = (Kind) c.getTag();
            boolean on = k == selected;
            int n = k == ALL ? all.size() : counts[Arrays.asList(KINDS).indexOf(k)];
            c.setText(all.isEmpty() ? k.label : k.label + "  " + n);
            c.setTextColor(on ? Color.WHITE : (n == 0 && !all.isEmpty() ? 0xFF5A5F68 : 0xFFC9CED6));
            GradientDrawable d = round(on ? (deleteMode ? DELETE_RED : ACCENT) : SURFACE, dp(18));
            c.setBackground(d);
        }
    }

    // ── delete mode ──────────────────────────────────────────────────────────────────────────
    // Hold a chip 3 s: it turns red and every tap on a file moves that file to the system trash
    // at once (no confirmation). "↩ Back" restores the most recent one, repeatedly. Tapping a
    // chip (or the Back key) leaves the mode; trashed files stay in the trash (30 days).
    private static final int DELETE_RED = 0xFFC62828;
    private boolean deleteMode, holdFired;
    private android.animation.ValueAnimator hold;
    private final java.util.ArrayDeque<Item> undoStack = new java.util.ArrayDeque<>();
    private TextView undoButton;

    private void startHold(TextView chip) {
        cancelHold();
        GradientDrawable bg = round(chip.getTag() == selected ? ACCENT : SURFACE, dp(18));
        chip.setBackground(bg);
        hold = android.animation.ValueAnimator.ofArgb(chip.getTag() == selected ? ACCENT : SURFACE, DELETE_RED);
        hold.setDuration(3000);
        hold.addUpdateListener(a -> bg.setColor((int) a.getAnimatedValue()));
        hold.addListener(new android.animation.AnimatorListenerAdapter() {
            boolean cancelled;
            @Override public void onAnimationCancel(android.animation.Animator a) { cancelled = true; }
            @Override public void onAnimationEnd(android.animation.Animator a) {
                if (cancelled) return;
                holdFired = true;
                chip.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
                enterDeleteMode((Kind) chip.getTag());
            }
        });
        hold.start();
    }

    private void cancelHold() {
        if (hold != null && hold.isRunning()) { hold.cancel(); styleChips(); }
        hold = null;
    }

    private void enterDeleteMode(Kind k) {
        deleteMode = true;
        selected = k;
        if (!picking) prefs.edit().putString("kind", selected.label).apply();
        undoStack.clear();
        styleChips();
        refresh();
        updateUndo();
        Toast.makeText(this, "Chế độ xoá: chạm file nào là chuyển file đó vào thùng rác", Toast.LENGTH_SHORT).show();
    }

    private void exitDeleteMode() {
        deleteMode = false;
        undoStack.clear();
        styleChips();
        updateUndo();
    }

    private void trash(Item it) {
        if (dropIfGone(it)) return;
        String err = setTrashed(it, true);
        if (err != null) { Toast.makeText(this, "Không xoá được: " + err, Toast.LENGTH_LONG).show(); return; }
        all.remove(it);
        undoStack.push(it);
        styleChips();
        refresh();
        updateUndo();
    }

    private void undoLast() {
        Item it = undoStack.peek();
        if (it == null) return;
        String err = setTrashed(it, false);
        if (err != null) { Toast.makeText(this, "Không khôi phục được: " + err, Toast.LENGTH_LONG).show(); return; }
        undoStack.pop();
        // Back into its newest-first slot. Undo runs newest-deleted first, so placing it ahead of
        // equal timestamps rebuilds the original order of files saved in the same second.
        int at = 0;
        while (at < all.size() && all.get(at).modified > it.modified) at++;
        all.add(at, it);
        styleChips();
        refresh();
        updateUndo();
    }

    private void updateUndo() {
        boolean show = deleteMode && !undoStack.isEmpty();
        undoButton.setVisibility(show ? View.VISIBLE : View.GONE);
        if (show) undoButton.setText("↩  Back" + (undoStack.size() > 1 ? "   (" + undoStack.size() + ")" : ""));
    }

    /**
     * System trash via MediaStore IS_TRASHED: the file is renamed to .trashed-<expiry>-name in
     * place, hidden from every app, restorable, and purged by the system after 30 days. With
     * "All files access" this needs no per-file consent dialog. Returns an error message or null.
     */
    private String setTrashed(Item it, boolean trashed) {
        android.content.ContentValues v = new android.content.ContentValues();
        v.put(MediaStore.MediaColumns.IS_TRASHED, trashed ? 1 : 0);
        Bundle extras = new Bundle();
        extras.putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE);   // to find it again for undo
        try {
            int n = getContentResolver().update(MediaStore.Files.getContentUri("external", it.id), v, extras);
            return n > 0 ? null : "không tìm thấy file";
        } catch (RuntimeException e) {
            return e.getMessage();
        }
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        if (deleteMode) { exitDeleteMode(); return; }
        super.onBackPressed();
    }

    // ── data ─────────────────────────────────────────────────────────────────────────────────
    private int generation;

    /** One MediaStore query for every supported extension; chips and search then filter in memory. */
    private void load() {
        final int gen = ++generation;
        if (all.isEmpty()) emptyView.setText("Đang tìm file…");
        io.execute(() -> {
            List<Item> found = queryMediaStore();
            runOnUiThread(() -> {
                if (gen != generation || isFinishing()) return;
                all.clear();
                all.addAll(found);
                styleChips();
                refresh();
            });
        });
    }

    private List<Item> queryMediaStore() {
        final String NAME = MediaStore.MediaColumns.DISPLAY_NAME, DATA = MediaStore.MediaColumns.DATA,
                TYPE = MediaStore.Files.FileColumns.MEDIA_TYPE, MIME = MediaStore.MediaColumns.MIME_TYPE;
        List<String> args = new ArrayList<>();
        StringBuilder sel = new StringBuilder("(");
        for (Kind k : KINDS) {
            for (String e : k.exts) {
                if (!args.isEmpty()) sel.append(" OR ");
                sel.append(NAME).append(" LIKE ?");
                args.add("%." + e);
            }
            if (k.isMedia()) {   // media: by type, or by MIME for files in .nomedia folders (type 0)
                sel.append(" OR ").append(TYPE).append(" = ").append(k.mediaType)
                   .append(" OR ").append(MIME).append(" LIKE '").append(k.mimePrefix).append("%'");
            }
        }
        sel.append(") AND ").append(DATA).append(" NOT LIKE '%/Android/data/%'")
           .append(" AND ").append(DATA).append(" NOT LIKE '%/Android/obb/%'")
           .append(" AND ").append(DATA).append(" NOT LIKE '%/.%'");          // hidden dirs/files (.thumbnails…)
        String[] proj = {MediaStore.MediaColumns._ID, DATA, NAME, MediaStore.MediaColumns.DATE_MODIFIED,
                MediaStore.MediaColumns.SIZE, TYPE, MIME};
        List<Item> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        try (Cursor c = getContentResolver().query(MediaStore.Files.getContentUri("external"), proj,
                sel.toString(), args.toArray(new String[0]), MediaStore.MediaColumns.DATE_MODIFIED + " DESC")) {
            if (c == null) return out;
            while (c.moveToNext()) {
                String path = c.getString(1);
                if (path == null || !seen.add(path)) continue;
                File f = new File(path);
                int mediaType = c.getInt(5);
                // Documents: the index can lag behind deletions. Media is kept in sync by the
                // system, and a stat per photo (thousands of them) would slow every refresh.
                if (mediaType == 0 && !f.isFile()) continue;
                String name = c.getString(2) != null ? c.getString(2) : f.getName();
                Item it = new Item(c.getLong(0), f, name, c.getLong(3) * 1000L, c.getLong(4), mediaType, c.getString(6));
                if (it.kind != null) out.add(it);
            }
        } catch (RuntimeException e) {
            runOnUiThread(() -> Toast.makeText(this, "Lỗi đọc danh sách: " + e.getMessage(), Toast.LENGTH_LONG).show());
        }
        return out;
    }

    /** Re-filter by chip + search + (picker) wanted MIME type, then rebuild dated sections. */
    private void refresh() {
        rows.clear();
        String q = query.toLowerCase(Locale.ROOT);
        String lastHeader = null;
        int shown = 0;
        long now = System.currentTimeMillis();
        for (Item it : all) {
            if (selected != ALL && it.kind != selected) continue;
            if (!q.isEmpty() && !it.name.toLowerCase(Locale.ROOT).contains(q)) continue;
            if (wantedMime != null && !mimeMatches(wantedMime, it.mime)) continue;
            String h = sectionFor(it.modified, now);
            if (!h.equals(lastHeader)) { rows.add(h); lastHeader = h; }
            rows.add(it);
            shown++;
        }
        countView.setText(NumberFormat.getInstance(new Locale("vi")).format(shown) + " file");
        if (!all.isEmpty() || !Environment.isExternalStorageManager()) {
            emptyView.setText(all.isEmpty() ? "" : q.isEmpty() ? "Không có file " + selected.label
                    : "Không có file nào tên chứa \"" + query + "\"");
        }
        adapter.notifyDataSetChanged();
    }

    private static boolean mimeMatches(String pattern, String mime) {
        if (pattern.endsWith("/*")) return mime.startsWith(pattern.substring(0, pattern.length() - 1));
        return pattern.equalsIgnoreCase(mime);
    }

    // ── actions ──────────────────────────────────────────────────────────────────────────────
    private void onPick(Item it) {
        if (dropIfGone(it)) return;
        Uri uri = FilesProvider.uriFor(it.file);
        if (picking) {
            // Persistable, so the caller can takePersistableUriPermission and reopen it next launch.
            Intent result = new Intent().setDataAndType(uri, it.mime)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
            result.setClipData(ClipData.newRawUri(it.name, uri));
            setResult(RESULT_OK, result);
            finish();
            return;
        }
        // Photos open in our own viewer, swiping through the photos of the list as it is now
        // (same chip, search and order). Long-press "Mở bằng app khác…" still reaches Gallery.
        if (it.kind == IMAGE) {
            List<ImageViewerActivity.Entry> photos = new ArrayList<>();
            int at = 0;
            for (Object o : rows) {
                if (!(o instanceof Item) || ((Item) o).kind != IMAGE) continue;
                Item p = (Item) o;
                if (p == it) at = photos.size();
                photos.add(new ImageViewerActivity.Entry(p.file,
                        timeLabel(p.modified) + "  ·  " + sizeLabel(p.size) + "  ·  " + p.folder));
            }
            ImageViewerActivity.open(this, photos, at);
            return;
        }
        // Videos/audio open through their MediaStore URI, so Gallery and players get the
        // item they know (swipe to neighbours, edit, details) rather than an anonymous stream.
        Uri media = it.mediaUri();
        Intent view = viewIntent(it, media != null ? media : uri);
        // Audio goes to our own recorder/player Fast Voice when it's installed; otherwise the
        // usual default app / chooser. (Long-press "Mở bằng app khác…" stays generic.)
        if (it.kind == AUDIO) {
            try {
                startActivity(new Intent(view).setPackage(FAST_VOICE));
                return;
            } catch (ActivityNotFoundException ignored) {
                // not installed → fall through to the generic intent
            }
        }
        try {
            startActivity(view);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, "Không có app nào mở được file ." + it.ext, Toast.LENGTH_SHORT).show();
        }
    }

    private static final String FAST_VOICE = "com.binhphuongab.fastvoice";

    private Intent viewIntent(Item it, Uri uri) {
        Intent view = new Intent(Intent.ACTION_VIEW).setDataAndType(uri, it.mime)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        view.setClipData(ClipData.newRawUri(it.name, uri));   // carries the grant through choosers
        return view;
    }

    private void showActions(Item it) {
        Uri uri = FilesProvider.uriFor(it.file);
        String[] options = {"Mở bằng app khác…", "Chia sẻ…", "Sao chép đường dẫn"};
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(it.name)
                .setItems(options, (d, which) -> {
                    if (which == 0) {
                        startActivity(Intent.createChooser(viewIntent(it, uri), "Mở bằng"));
                    } else if (which == 1) {
                        Intent send = new Intent(Intent.ACTION_SEND).setType(it.mime)
                                .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                        send.setClipData(ClipData.newRawUri(it.name, uri));
                        startActivity(Intent.createChooser(send, "Chia sẻ"));
                    } else {
                        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                        cm.setPrimaryClip(ClipData.newPlainText("path", it.file.getAbsolutePath()));
                        Toast.makeText(this, "Đã chép đường dẫn", Toast.LENGTH_SHORT).show();
                    }
                }).show();
    }

    // ── list rows ────────────────────────────────────────────────────────────────────────────
    private final class RowAdapter extends BaseAdapter {
        @Override public int getCount() { return rows.size(); }
        @Override public Object getItem(int i) { return rows.get(i); }
        @Override public long getItemId(int i) { return i; }
        @Override public int getViewTypeCount() { return 2; }
        @Override public int getItemViewType(int i) { return rows.get(i) instanceof String ? 0 : 1; }
        @Override public boolean isEnabled(int i) { return rows.get(i) instanceof Item; }

        @Override public View getView(int pos, View convert, ViewGroup parent) {
            Object o = rows.get(pos);
            if (o instanceof String) {
                TextView h = convert instanceof TextView ? (TextView) convert : headerView();
                h.setText((String) o);
                return h;
            }
            Item it = (Item) o;
            LinearLayout row = convert instanceof LinearLayout ? (LinearLayout) convert : fileRow();
            FrameLayout tile = (FrameLayout) row.getChildAt(0);
            TextView badge = (TextView) tile.getChildAt(0);
            ImageView thumb = (ImageView) tile.getChildAt(1);
            LinearLayout col = (LinearLayout) row.getChildAt(1);
            badge.setText(it.ext.length() > 4 ? it.ext.substring(0, 4).toUpperCase(Locale.ROOT)
                    : it.ext.toUpperCase(Locale.ROOT));
            badge.setBackground(round(it.kind != null ? it.kind.color : 0xFF5B6270, dp(8)));
            // Photos and videos get a 2.5× tile so the picture is recognisable; rows are recycled
            // across kinds, so the size is set on every bind.
            int side = dp(tileDp(it));
            ViewGroup.LayoutParams lp = tile.getLayoutParams();
            if (lp.width != side) { lp.width = side; lp.height = side; tile.setLayoutParams(lp); }
            bindThumb(thumb, it);
            TextView nameView = (TextView) col.getChildAt(0);
            nameView.setMaxLines(side > dp(TILE_DP) ? 3 : 2);  // the tall media tile leaves room for a 3rd line
            nameView.setText(stripExt(it.name));
            ((TextView) col.getChildAt(1)).setText(timeLabel(it.modified) + "  ·  " + sizeLabel(it.size)
                    + "  ·  " + it.folder);
            return row;
        }
    }

    private TextView headerView() {
        TextView h = text("", 13, ACCENT_TEXT);
        h.setTypeface(Typeface.DEFAULT_BOLD);
        h.setPadding(dp(18), dp(14), dp(18), dp(4));
        return h;
    }

    private LinearLayout fileRow() {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(14), dp(9), dp(14), dp(9));
        row.setBackground(getDrawable(android.R.drawable.list_selector_background));
        // Tile = coloured extension badge, with the photo/video thumbnail laid over it once loaded.
        FrameLayout tile = new FrameLayout(this);
        TextView badge = text("", 11, Color.WHITE);
        badge.setTypeface(Typeface.DEFAULT_BOLD);
        badge.setGravity(Gravity.CENTER);
        tile.addView(badge, new FrameLayout.LayoutParams(-1, -1));
        ImageView thumb = new ImageView(this);
        thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
        thumb.setBackground(round(SURFACE, dp(8)));
        thumb.setClipToOutline(true);                       // rounded corners like the badge
        thumb.setVisibility(View.GONE);
        tile.addView(thumb, new FrameLayout.LayoutParams(-1, -1));
        row.addView(tile, new LinearLayout.LayoutParams(dp(TILE_DP), dp(TILE_DP)));
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(12), 0, 0, 0);
        TextView name = text("", 15, TEXT);
        name.setMaxLines(2);
        name.setEllipsize(TextUtils.TruncateAt.END);
        TextView sub = text("", 12, MUTED);
        sub.setSingleLine(true);
        sub.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        col.addView(name);
        col.addView(sub);
        row.addView(col, new LinearLayout.LayoutParams(0, -2, 1));
        return row;
    }

    // ── formatting ───────────────────────────────────────────────────────────────────────────
    /** Extension first (documents), then MediaStore media type, then MIME prefix (.nomedia folders). */
    private static Kind kindOf(String ext, int mediaType, String mime) {
        for (Kind k : KINDS) for (String e : k.exts) if (e.equals(ext)) return k;
        for (Kind k : KINDS) if (k.isMedia() && k.mediaType == mediaType) return k;
        if (mime != null) {
            String m = mime.toLowerCase(Locale.ROOT);
            for (Kind k : KINDS) if (k.isMedia() && m.startsWith(k.mimePrefix)) return k;
        }
        return null;
    }

    // ── thumbnails ───────────────────────────────────────────────────────────────────────────
    private static final int TILE_DP = 46;                        // badge tile (documents, audio)
    private static final int MEDIA_TILE_DP = 115;                 // photos & videos: 2.5 × 46

    private static int tileDp(Item it) {
        return it.kind == IMAGE || it.kind == VIDEO ? MEDIA_TILE_DP : TILE_DP;
    }

    private final ExecutorService thumbIo = Executors.newFixedThreadPool(3);
    private final Set<Long> noThumb = new HashSet<>();            // audio without album art, broken files
    private final LruCache<Long, Bitmap> thumbs = new LruCache<Long, Bitmap>(
            (int) (Runtime.getRuntime().maxMemory() / 1024 / 8)) {    // ⅛ of the heap, in KB
        @Override protected int sizeOf(Long k, Bitmap b) { return b.getByteCount() / 1024; }
    };

    /** Show the cached thumbnail, or the badge while the system thumbnail loads off the UI thread. */
    private void bindThumb(ImageView view, Item it) {
        Uri media = it.mediaUri();
        view.setTag(it.id);
        Bitmap cached = media == null ? null : thumbs.get(it.id);
        if (cached != null) { view.setImageBitmap(cached); view.setVisibility(View.VISIBLE); return; }
        view.setImageDrawable(null);
        view.setVisibility(View.GONE);
        if (media == null || noThumb.contains(it.id)) return;
        final int px = it.kind == IMAGE || it.kind == VIDEO ? dp(tileDp(it)) : dp(TILE_DP) * 2;
        thumbIo.execute(() -> {
            if (!Long.valueOf(it.id).equals(view.getTag())) return;  // row already recycled
            Bitmap b;
            try {
                // Audio: only cover art embedded in the file itself. MediaStore's audio thumbnail
                // falls back to any picture in the same folder, so a podcast next to photos
                // would show a random photo.
                b = it.kind == AUDIO ? embeddedArt(it.file, px)
                        : getContentResolver().loadThumbnail(media, new Size(px, px), null);
                if (b == null) throw new java.io.FileNotFoundException("no cover art");
            } catch (Exception e) {
                runOnUiThread(() -> noThumb.add(it.id));
                return;
            }
            final Bitmap bmp = b;
            runOnUiThread(() -> {
                thumbs.put(it.id, bmp);
                if (Long.valueOf(it.id).equals(view.getTag())) {
                    view.setImageBitmap(bmp);
                    view.setVisibility(View.VISIBLE);
                }
            });
        });
    }

    /** Cover art stored inside an audio file (ID3 APIC, MP4 covr…), downsampled; null if none. */
    private static Bitmap embeddedArt(File f, int px) throws java.io.IOException {
        android.media.MediaMetadataRetriever r = new android.media.MediaMetadataRetriever();
        try {
            r.setDataSource(f.getAbsolutePath());
            byte[] art = r.getEmbeddedPicture();
            if (art == null) return null;
            android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            android.graphics.BitmapFactory.decodeByteArray(art, 0, art.length, o);
            o.inSampleSize = 1;
            while (Math.min(o.outWidth, o.outHeight) / (o.inSampleSize * 2) >= px) o.inSampleSize *= 2;
            o.inJustDecodeBounds = false;
            return android.graphics.BitmapFactory.decodeByteArray(art, 0, art.length, o);
        } catch (RuntimeException e) {
            return null;                                           // unreadable / unsupported file
        } finally {
            r.release();
        }
    }

    private static String stripExt(String name) {
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    /** "/storage/emulated/0/Dropsync_x/Library/Claude Markdown" → "Library/Claude Markdown". */
    private static String shortFolder(String parent) {
        if (parent == null) return "";
        String p = parent.replaceFirst("^/storage/emulated/0/?", "");
        if (p.isEmpty()) return "Bộ nhớ trong";
        String[] s = p.split("/");
        return s.length <= 2 ? p : s[s.length - 2] + "/" + s[s.length - 1];
    }

    private static String sectionFor(long t, long now) {
        Calendar today = Calendar.getInstance();
        today.setTimeInMillis(now);
        today.set(Calendar.HOUR_OF_DAY, 0); today.set(Calendar.MINUTE, 0);
        today.set(Calendar.SECOND, 0); today.set(Calendar.MILLISECOND, 0);
        long start = today.getTimeInMillis(), day = 86_400_000L;
        if (t >= start) return "Hôm nay";
        if (t >= start - day) return "Hôm qua";
        if (t >= start - 6 * day) return "7 ngày qua";
        if (t >= start - 29 * day) return "30 ngày qua";
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(t);
        return "Tháng " + (c.get(Calendar.MONTH) + 1) + "/" + c.get(Calendar.YEAR);
    }

    private static String timeLabel(long t) {
        Calendar now = Calendar.getInstance(), c = Calendar.getInstance();
        c.setTimeInMillis(t);
        String f = c.get(Calendar.YEAR) != now.get(Calendar.YEAR) ? "dd/MM/yyyy"
                : c.get(Calendar.DAY_OF_YEAR) == now.get(Calendar.DAY_OF_YEAR) ? "HH:mm" : "dd/MM HH:mm";
        return new SimpleDateFormat(f, Locale.ROOT).format(new Date(t));
    }

    private static String sizeLabel(long b) {
        if (b < 1024) return b + " B";
        if (b < 1024 * 1024) return String.format(Locale.ROOT, "%.1f KB", b / 1024.0);
        return String.format(Locale.ROOT, "%.1f MB", b / 1048576.0);
    }

    // ── small helpers ────────────────────────────────────────────────────────────────────────
    private TextView text(String s, int sp, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        return t;
    }

    private static GradientDrawable round(int color, int radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(radius);
        return d;
    }

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private void hideKeyboard() {
        InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        imm.hideSoftInputFromWindow(search.getWindowToken(), 0);
        search.clearFocus();
    }
}
