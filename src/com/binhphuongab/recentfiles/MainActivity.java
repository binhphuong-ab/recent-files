package com.binhphuongab.recentfiles;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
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
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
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
 * Every document on the phone, newest first, one tap to narrow by type (.md, .pdf, .html, .docx…)
 * and a search box over file names. Launched from the home screen it opens the tapped file in its
 * default app; launched as GET_CONTENT (the system picker's "Browse files in other apps" row) it
 * hands the tapped file back to the app that asked.
 */
public class MainActivity extends Activity {

    // ── file types ───────────────────────────────────────────────────────────────────────────
    private static final class Kind {
        final String label; final String[] exts; final int color;
        Kind(String label, int color, String... exts) { this.label = label; this.color = color; this.exts = exts; }
    }
    private static final Kind ALL = new Kind("Tất cả", 0);
    private static final Kind[] KINDS = {
            new Kind("MD", 0xFF1F6B47, "md", "markdown"),
            new Kind("PDF", 0xFFB03A2E, "pdf"),
            new Kind("HTML", 0xFFC0612B, "html", "htm", "mhtml"),
            new Kind("DOCX", 0xFF2B579A, "docx", "doc"),
            new Kind("XLSX", 0xFF4D7C0F, "xlsx", "xls", "csv"),
            new Kind("PPTX", 0xFFB7472A, "pptx", "ppt"),
            new Kind("TXT", 0xFF5B6270, "txt"),
            new Kind("EPUB", 0xFF0E7490, "epub"),
            new Kind("ZIP", 0xFF7A5C3E, "zip", "rar", "7z"),
            new Kind("APK", 0xFF3B6E52, "apk"),
    };

    private static final class Item {
        final File file; final String name; final String ext; final long modified; final long size;
        final Kind kind; final String folder;
        Item(File file, String name, long modified, long size) {
            this.file = file; this.name = name; this.modified = modified; this.size = size;
            this.ext = FilesProvider.extOf(name);
            this.kind = kindOf(ext);
            this.folder = shortFolder(file.getParent());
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
                if (FilesProvider.mimeFor("x." + k.exts[0]).equalsIgnoreCase(wantedMime)) {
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
        if (granted) load();
    }

    @Override protected void onDestroy() { io.shutdownNow(); super.onDestroy(); }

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
        TextView title = text(picking ? "Chọn file" : "File gần đây", 24, TEXT);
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
            if (o instanceof Item) onPick((Item) o);
        });
        list.setOnItemLongClickListener((p, v, pos, id) -> {
            Object o = rows.get(pos);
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
        root.addView(frame, new LinearLayout.LayoutParams(-1, 0, 1));

        setContentView(root);
        styleChips();
    }

    private void addChip(Kind k) {
        TextView c = text(k.label, 14, TEXT);
        c.setTag(k);
        c.setPadding(dp(14), dp(7), dp(14), dp(7));
        c.setOnClickListener(v -> {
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
            GradientDrawable d = round(on ? ACCENT : SURFACE, dp(18));
            c.setBackground(d);
        }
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
        List<String> exts = new ArrayList<>();
        for (Kind k : KINDS) exts.addAll(Arrays.asList(k.exts));
        StringBuilder sel = new StringBuilder("(");
        String[] args = new String[exts.size()];
        for (int i = 0; i < exts.size(); i++) {
            if (i > 0) sel.append(" OR ");
            sel.append(MediaStore.MediaColumns.DISPLAY_NAME).append(" LIKE ?");
            args[i] = "%." + exts.get(i);
        }
        sel.append(") AND ").append(MediaStore.MediaColumns.DATA).append(" NOT LIKE '%/Android/data/%'")
           .append(" AND ").append(MediaStore.MediaColumns.DATA).append(" NOT LIKE '%/Android/obb/%'")
           .append(" AND ").append(MediaStore.MediaColumns.DATA).append(" NOT LIKE '%/.%'"); // hidden dirs/files
        String[] proj = {MediaStore.MediaColumns.DATA, MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.DATE_MODIFIED, MediaStore.MediaColumns.SIZE};
        List<Item> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        try (Cursor c = getContentResolver().query(MediaStore.Files.getContentUri("external"), proj,
                sel.toString(), args, MediaStore.MediaColumns.DATE_MODIFIED + " DESC")) {
            if (c == null) return out;
            while (c.moveToNext()) {
                String path = c.getString(0);
                if (path == null || !seen.add(path)) continue;
                File f = new File(path);
                if (!f.isFile()) continue;                     // index can lag behind deletions
                String name = c.getString(1) != null ? c.getString(1) : f.getName();
                out.add(new Item(f, name, c.getLong(2) * 1000L, c.getLong(3)));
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
            if (wantedMime != null && !mimeMatches(wantedMime, FilesProvider.mimeFor(it.name))) continue;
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
        Uri uri = FilesProvider.uriFor(it.file);
        if (picking) {
            // Persistable, so the caller can takePersistableUriPermission and reopen it next launch.
            Intent result = new Intent().setDataAndType(uri, FilesProvider.mimeFor(it.name))
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
            result.setClipData(ClipData.newRawUri(it.name, uri));
            setResult(RESULT_OK, result);
            finish();
            return;
        }
        Intent view = viewIntent(it, uri);
        try {
            startActivity(view);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, "Không có app nào mở được file ." + it.ext, Toast.LENGTH_SHORT).show();
        }
    }

    private Intent viewIntent(Item it, Uri uri) {
        Intent view = new Intent(Intent.ACTION_VIEW).setDataAndType(uri, FilesProvider.mimeFor(it.name))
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
                        Intent send = new Intent(Intent.ACTION_SEND).setType(FilesProvider.mimeFor(it.name))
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
            TextView badge = (TextView) row.getChildAt(0);
            LinearLayout col = (LinearLayout) row.getChildAt(1);
            badge.setText(it.ext.length() > 4 ? it.ext.substring(0, 4).toUpperCase(Locale.ROOT)
                    : it.ext.toUpperCase(Locale.ROOT));
            badge.setBackground(round(it.kind != null ? it.kind.color : 0xFF5B6270, dp(8)));
            ((TextView) col.getChildAt(0)).setText(stripExt(it.name));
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
        TextView badge = text("", 11, Color.WHITE);
        badge.setTypeface(Typeface.DEFAULT_BOLD);
        badge.setGravity(Gravity.CENTER);
        row.addView(badge, new LinearLayout.LayoutParams(dp(46), dp(40)));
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
    private static Kind kindOf(String ext) {
        for (Kind k : KINDS) for (String e : k.exts) if (e.equals(ext)) return k;
        return null;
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
