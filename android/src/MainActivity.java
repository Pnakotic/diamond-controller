package app.asx.adaptercheck;

import android.Manifest;
import android.app.Activity;
import android.bluetooth.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.*;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import app.asx.adaptercheck.VehicleCheck.Mode;
import java.util.*;

public final class MainActivity extends Activity {
    private static final String VERSION = "0.9.0";
    private static final UUID SPP = UUID.fromString("00001101-0000-1000-8000-00805f9b34fb");
    private static final int NAVY = 0xff102d3b, TEAL = 0xff006857, GRAY = 0xff465e68, MINT = 0xffdef2ed;
    private static final String PERMISSION = Manifest.permission.BLUETOOTH_CONNECT;
    private static final int REQ_SAVE_REPORT = 2;
    private static final int REQ_COMPARE_FILE = 3;
    private static final int REQ_SAVE_KON = 4;
    private static final int REQ_SAVE_CUF = 5;
    private static final int REQ_LOAD_FILE = 6;
    private static final int TAB_SUMMARY = 0, TAB_CUSTOM = 1, TAB_VARIANT = 2;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final List<BluetoothDevice> devices = new ArrayList<>();
    private LinearLayout column, tabRow;
    private TextView status, report;
    private EditText filterBox;
    private Button action, copy, settings, save, saveKon, saveCuf, compare, inspectFile;
    private Button tabSummary, tabCustom, tabVariant;
    private ScrollView scroll;
    private final List<Button> actions = new ArrayList<>();
    private String started = "", reportStatus = "", summaryText = "";
    private byte[] pendingBytes;
    private Etacs.Capture activeCapture;
    private int activeTab = TAB_SUMMARY;
    private Spinner picker;
    private Session session;
    private boolean permissionNeeded;

    private int dp(int n) { return Math.round(n * getResources().getDisplayMetrics().density); }

    private GradientDrawable panel(int color) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(14));
        return shape;
    }

    private void add(View v, int gap) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(gap);
        column.addView(v, lp);
    }

    private TextView label(String text, int size, int color, boolean bold, int gap) {
        TextView v = new TextView(this);
        v.setText(text); v.setTextSize(size); v.setTextColor(color);
        if (bold) v.setTypeface(Typeface.DEFAULT_BOLD);
        add(v, gap);
        return v;
    }

    private Button makeButton(String text, boolean primary, View.OnClickListener listener) {
        Button b = new Button(this);
        b.setAllCaps(false); b.setText(text); b.setTextSize(15); b.setMinHeight(dp(48));
        b.setTextColor(primary ? Color.WHITE : TEAL);
        b.setBackground(panel(primary ? TEAL : MINT));
        b.setOnClickListener(listener);
        return b;
    }

    private Button button(String text, boolean primary, View.OnClickListener listener) {
        Button b = makeButton(text, primary, listener);
        add(b, 10);
        return b;
    }

    private Button tabButton(String text, int tabIndex) {
        Button b = makeButton(text, false, v -> {
            activeTab = tabIndex;
            renderReportView();
        });
        b.setTextSize(14);
        b.setMinHeight(dp(42));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
        if (tabIndex > 0) lp.leftMargin = dp(6);
        tabRow.addView(b, lp);
        return b;
    }

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        scroll = new ScrollView(this);
        scroll.setBackgroundColor(0xfff4f8f9);
        if (Build.VERSION.SDK_INT >= 35) {
            scroll.setOnApplyWindowInsetsListener((v, w) -> {
                Insets i = w.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                v.setPadding(i.left, i.top, i.right, i.bottom);
                return w;
            });
            getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
        }
        column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setPadding(dp(22), dp(24), dp(22), dp(32));
        scroll.addView(column);
        setContentView(scroll);

        label("DIAMOND CONTROLLER   /   " + VERSION, 12, TEAL, true, 0);
        label("ASX ETACS diagnostics", 30, NAVY, true, 4);
        label("Park safely and close other OBD apps. Switch the ignition on for vehicle readings.", 16, GRAY, false, 8);
        label("Paired device", 15, NAVY, true, 20);

        picker = new Spinner(this);
        picker.setMinimumHeight(dp(52)); picker.setBackground(panel(Color.WHITE));
        picker.setPrompt("Choose your OBD adapter");
        add(picker, 6);

        action = button("Check adapter only", true, v -> startOrCancel(Mode.ADAPTER));
        actions.add(button("Read snapshot", false, v -> startOrCancel(Mode.SNAPSHOT)));
        actions.add(button("Start live", false, v -> startOrCancel(Mode.LIVE)));
        actions.add(button("Read stored codes", false, v -> startOrCancel(Mode.CODES)));
        actions.add(button("Identify ETACS", false, v -> confirmEtacs(Mode.ETACS)));
        actions.add(button("Read ETACS Variant + Custom", false, v -> confirmEtacs(Mode.ETACS_FULL)));
        inspectFile = button("Inspect saved file (.kon / .cuf / .txt)", false, v -> openDocument(REQ_LOAD_FILE));
        settings = button("Bluetooth settings", false, v -> {
            try { startActivity(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS)); }
            catch (ActivityNotFoundException e) { status.setText("Open Bluetooth settings on your phone."); }
        });

        status = label("", 16, NAVY, true, 18);

        tabRow = new LinearLayout(this);
        tabRow.setOrientation(LinearLayout.HORIZONTAL);
        tabSummary = tabButton("Summary", TAB_SUMMARY);
        tabCustom = tabButton("Custom", TAB_CUSTOM);
        tabVariant = tabButton("Variant", TAB_VARIANT);
        add(tabRow, 10);

        filterBox = new EditText(this);
        filterBox.setHint("Filter settings (e.g. mirror, wiper, drl, lock…)");
        filterBox.setSingleLine(true);
        filterBox.setTextSize(15);
        filterBox.setTextColor(NAVY);
        filterBox.setPadding(dp(14), dp(12), dp(14), dp(12));
        filterBox.setBackground(panel(Color.WHITE));
        filterBox.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                if (activeTab != TAB_SUMMARY) renderReportView();
            }
        });
        add(filterBox, 8);

        report = label("", 14, 0xffb3f6e5, false, 10);
        report.setTypeface(Typeface.MONOSPACE);
        report.setPadding(dp(16), dp(16), dp(16), dp(16));
        report.setBackground(panel(NAVY));
        report.setTextIsSelectable(true);

        saveKon = button("Save Variant backup (.kon)", false, v -> exportCodingBackup(true));
        saveCuf = button("Save Custom backup (.cuf)", false, v -> exportCodingBackup(false));
        copy = button("Copy results", false, v -> {
            ClipboardManager cm = getSystemService(ClipboardManager.class);
            cm.setPrimaryClip(ClipData.newPlainText("Diamond Controller " + VERSION, fullReportText()));
            if (Build.VERSION.SDK_INT < 33) Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show();
        });
        save = button("Save text report", false, v -> exportTextReport());
        compare = button("Compare with saved file", false, v -> openDocument(REQ_COMPARE_FILE));
        label("Phase 1 read-only diagnostics & backups. No fault clearing or coding writes.", 14, GRAY, false, 16);

        if (saved != null) {
            started = saved.getString("started", "");
            reportStatus = saved.getString("reportStatus", "");
            summaryText = saved.getString("summaryText", "");
            activeTab = saved.getInt("activeTab", TAB_SUMMARY);
            filterBox.setText(saved.getString("filter", ""));
            activeCapture = restoreCapture(saved);
            status.setText(saved.getString("status", ""));
        }
        renderReportView();
    }

    private void renderReportView() {
        boolean hasCapture = activeCapture != null && activeCapture.hasCoding();
        boolean showTabs = session == null && hasCapture;
        tabRow.setVisibility(showTabs ? View.VISIBLE : View.GONE);
        if (showTabs) {
            int customCount = activeCapture.hasCustom() ? EtacsCatalog.decode(EtacsCatalog.Bank.CUSTOM, activeCapture.customData).size() : 0;
            int variantCount = activeCapture.hasVariant() ? EtacsCatalog.decode(EtacsCatalog.Bank.VARIANT, activeCapture.variantData).size() : 0;
            tabCustom.setVisibility(activeCapture.hasCustom() ? View.VISIBLE : View.GONE);
            tabVariant.setVisibility(activeCapture.hasVariant() ? View.VISIBLE : View.GONE);
            tabCustom.setText("Custom (" + customCount + ")");
            tabVariant.setText("Variant (" + variantCount + ")");
            if (activeTab == TAB_CUSTOM && !activeCapture.hasCustom()) activeTab = TAB_SUMMARY;
            if (activeTab == TAB_VARIANT && !activeCapture.hasVariant()) activeTab = TAB_SUMMARY;
            styleTab(tabSummary, activeTab == TAB_SUMMARY);
            styleTab(tabCustom, activeTab == TAB_CUSTOM);
            styleTab(tabVariant, activeTab == TAB_VARIANT);
        } else {
            activeTab = TAB_SUMMARY;
        }

        boolean showFilter = showTabs && activeTab != TAB_SUMMARY;
        filterBox.setVisibility(showFilter ? View.VISIBLE : View.GONE);

        String shown;
        if (showTabs && activeTab == TAB_CUSTOM) {
            shown = EtacsCatalog.formatDecoded(EtacsCatalog.Bank.CUSTOM, activeCapture.customData, filterBox.getText().toString());
        } else if (showTabs && activeTab == TAB_VARIANT) {
            shown = EtacsCatalog.formatDecoded(EtacsCatalog.Bank.VARIANT, activeCapture.variantData, filterBox.getText().toString());
        } else {
            shown = summaryText;
        }

        report.setText(shown);
        report.setVisibility(shown.isEmpty() ? View.GONE : View.VISIBLE);

        boolean idleWithReport = session == null && !summaryText.isEmpty();
        save.setVisibility(idleWithReport ? View.VISIBLE : View.GONE);
        copy.setVisibility(idleWithReport ? View.VISIBLE : View.GONE);
        saveKon.setVisibility(session == null && activeCapture != null && activeCapture.hasVariant() ? View.VISIBLE : View.GONE);
        saveCuf.setVisibility(session == null && activeCapture != null && activeCapture.hasCustom() ? View.VISIBLE : View.GONE);
        boolean canCompare = idleWithReport && (CustomComparison.supported(summaryText) || hasCapture);
        compare.setVisibility(canCompare ? View.VISIBLE : View.GONE);
    }

    private void styleTab(Button b, boolean selected) {
        b.setTextColor(selected ? Color.WHITE : TEAL);
        b.setBackground(panel(selected ? TEAL : MINT));
    }

    private Etacs.Capture restoreCapture(Bundle b) {
        String varHex = b.getString("cap_var", "");
        String trHex = b.getString("cap_tr", "");
        String cusHex = b.getString("cap_cus", "");
        if (varHex.isEmpty() && cusHex.isEmpty()) return null;
        return new Etacs.Capture(
                b.getString("cap_part", ""),
                b.getString("cap_sw", ""),
                b.getInt("cap_diag", -1),
                b.getString("cap_vin", ""),
                varHex.isEmpty() ? null : EtacsCatalog.parseHex(varHex),
                trHex.isEmpty() ? null : EtacsCatalog.parseHex(trHex),
                cusHex.isEmpty() ? null : EtacsCatalog.parseHex(cusHex),
                null,
                b.getString("cap_src", ""));
    }

    @Override protected void onSaveInstanceState(Bundle b) {
        b.putString("started", started);
        b.putString("reportStatus", session == null ? reportStatus : interruption());
        b.putString("summaryText", summaryText);
        b.putInt("activeTab", activeTab);
        b.putString("filter", filterBox.getText().toString());
        b.putString("status", session == null ? status.getText().toString() : interruption());
        if (activeCapture != null && activeCapture.hasCoding()) {
            b.putString("cap_part", activeCapture.part);
            b.putString("cap_sw", activeCapture.software);
            b.putInt("cap_diag", activeCapture.diagVersion);
            b.putString("cap_vin", activeCapture.vin);
            b.putString("cap_var", EtacsCatalog.toHex(activeCapture.variantData));
            b.putString("cap_tr", EtacsCatalog.toHex(activeCapture.variantTrailer));
            b.putString("cap_cus", EtacsCatalog.toHex(activeCapture.customData));
            b.putString("cap_src", activeCapture.sourceLabel);
        }
        super.onSaveInstanceState(b);
    }

    @Override protected void onResume() {
        super.onResume();
        if (session == null) refresh();
    }

    private void refresh() {
        permissionNeeded = Build.VERSION.SDK_INT >= 31 && checkSelfPermission(PERMISSION) != PackageManager.PERMISSION_GRANTED;
        vehicleActions(false);
        picker.setVisibility(View.GONE);
        action.setText(permissionNeeded ? "Allow nearby devices" : "Check adapter only");
        action.setEnabled(true);
        if (permissionNeeded) {
            status.setText("Access is needed to list paired devices and connect. You can still inspect saved .kon/.cuf/.txt files offline.");
            return;
        }
        try {
            BluetoothAdapter adapter = getSystemService(BluetoothManager.class).getAdapter();
            if (adapter == null || !adapter.isEnabled()) {
                status.setText("Turn on Bluetooth to connect to your OBD adapter, or inspect a saved file offline.");
                action.setEnabled(false);
                return;
            }
            BluetoothDevice previous = null;
            int index = picker.getSelectedItemPosition() - 1;
            if (index >= 0 && index < devices.size()) previous = devices.get(index);
            devices.clear();
            List<String> labels = new ArrayList<>();
            labels.add("Choose your adapter  ▾");
            for (BluetoothDevice d : adapter.getBondedDevices()) {
                if (d.getType() == BluetoothDevice.DEVICE_TYPE_LE) continue;
                String name = d.getName();
                String address = d.getAddress();
                labels.add((name == null ? "Unnamed" : name) + "  ·  " + address.substring(address.length() - 5));
                devices.add(d);
            }
            if (devices.isEmpty()) {
                action.setEnabled(false);
                status.setText("No paired Classic devices. Pair the adapter in Bluetooth settings, or inspect a saved file offline.");
                return;
            }
            ArrayAdapter<String> list = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, labels);
            list.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
            picker.setAdapter(list);
            picker.setSelection(devices.indexOf(previous) + 1);
            picker.setVisibility(View.VISIBLE);
            vehicleActions(true);
            if (summaryText.isEmpty() && session == null) status.setText("Select only your OBD adapter.");
        } catch (SecurityException e) {
            action.setEnabled(false); status.setText("Allow Nearby devices in app settings and reopen.");
        }
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] grants) {
        super.onRequestPermissionsResult(code, permissions, grants);
        if (code == 1) refresh();
    }

    private void vehicleActions(boolean visible) {
        for (Button b : actions) b.setVisibility(visible ? View.VISIBLE : View.GONE);
    }

    private String fullReportText() {
        StringBuilder sb = new StringBuilder();
        sb.append("Diamond Controller ").append(VERSION)
          .append("\nStarted ").append(started)
          .append("\n").append(reportStatus)
          .append("\n").append(summaryText);
        if (activeCapture != null && activeCapture.hasCustom()) {
            sb.append("\n\n=== Decoded Custom ===\n")
              .append(EtacsCatalog.formatDecoded(EtacsCatalog.Bank.CUSTOM, activeCapture.customData, ""));
        }
        if (activeCapture != null && activeCapture.hasVariant()) {
            sb.append("\n\n=== Decoded Variant ===\n")
              .append(EtacsCatalog.formatDecoded(EtacsCatalog.Bank.VARIANT, activeCapture.variantData, ""));
        }
        return sb.toString();
    }

    private void exportTextReport() {
        pendingBytes = fullReportText().getBytes(StandardCharsets.UTF_8);
        String date = new java.text.SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date());
        createDocument(REQ_SAVE_REPORT, "text/plain", "Diamond-Controller-" + date + ".txt");
    }

    private void exportCodingBackup(boolean variant) {
        if (activeCapture == null) return;
        byte[] data = variant ? activeCapture.variantData : activeCapture.customData;
        if (data.length == 0) return;
        pendingBytes = CodingFile.encode(activeCapture.vin, activeCapture.part, data);
        String date = new java.text.SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date());
        String partTag = activeCapture.part.isEmpty() ? "ETACS" : activeCapture.part;
        String ext = variant ? ".kon" : ".cuf";
        createDocument(variant ? REQ_SAVE_KON : REQ_SAVE_CUF, "application/octet-stream",
                "ETACS-" + partTag + "-" + date + ext);
    }

    private void createDocument(int reqCode, String mime, String title) {
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType(mime)
                .putExtra(Intent.EXTRA_TITLE, title);
        try { startActivityForResult(intent, reqCode); }
        catch (ActivityNotFoundException e) {
            pendingBytes = null;
            Toast.makeText(this, "No file picker available. Use Copy results.", Toast.LENGTH_LONG).show();
        }
    }

    private void openDocument(int reqCode) {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*");
        try { startActivityForResult(intent, reqCode); }
        catch (ActivityNotFoundException e) {
            Toast.makeText(this, "No file picker available.", Toast.LENGTH_LONG).show();
        }
    }

    private void notifyUser(String message) {
        ui.post(() -> Toast.makeText(this, message, Toast.LENGTH_LONG).show());
    }

    private String queryDisplayName(Uri uri) {
        try (Cursor c = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) return c.getString(0);
        } catch (RuntimeException ignored) {}
        return uri.getLastPathSegment();
    }

    private byte[] readAllBytes(Uri uri, int maxBytes) throws IOException {
        try (InputStream in = getContentResolver().openInputStream(uri)) {
            if (in == null) throw new IOException("Cannot open file.");
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[2048];
            int n;
            while ((n = in.read(buf)) != -1) {
                if (out.size() + n > maxBytes) throw new IOException("File too large.");
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        byte[] exportData = pendingBytes;
        pendingBytes = null;
        if (result != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        String currentSummary = summaryText;
        Etacs.Capture currentCap = activeCapture;
        new Thread(() -> {
            try {
                if ((request == REQ_SAVE_REPORT || request == REQ_SAVE_KON || request == REQ_SAVE_CUF) && exportData != null) {
                    try (OutputStream out = getContentResolver().openOutputStream(uri, "wt")) {
                        if (out == null) throw new IOException();
                        out.write(exportData);
                    }
                    String what = request == REQ_SAVE_KON ? "Variant backup (.kon) saved"
                            : request == REQ_SAVE_CUF ? "Custom backup (.cuf) saved" : "Report saved";
                    notifyUser(what);
                } else if (request == REQ_LOAD_FILE) {
                    String name = queryDisplayName(uri);
                    byte[] raw = readAllBytes(uri, 65536);
                    Etacs.Capture loaded = CustomComparison.loadSavedFile(raw, name);
                    StringBuilder summary = new StringBuilder();
                    summary.append(loaded.sourceLabel);
                    if (name != null && !name.isEmpty()) summary.append("\nFile · ").append(name);
                    if (!loaded.part.isEmpty()) summary.append("\nETACS part · ").append(loaded.part);
                    if (!loaded.software.isEmpty()) summary.append("\nSoftware part · ").append(loaded.software);
                    if (loaded.diagVersion >= 0) summary.append("\nDiagnostic version · ").append(loaded.diagVersion);
                    if (loaded.hasVariant()) {
                        String hex = EtacsCatalog.toHex(loaded.variantData);
                        summary.append("\n\nVariant data · ").append(loaded.variantData.length)
                               .append(" bytes (CRC ").append(CodingFile.crc16(hex)).append(")\n").append(hex);
                    }
                    if (loaded.hasCustom()) {
                        String hex = EtacsCatalog.toHex(loaded.customData);
                        summary.append("\n\nAuto fold mirror · ").append(EtacsCatalog.decodeMirrorSetting(loaded.customData))
                               .append("\nCustom data · ").append(loaded.customData.length)
                               .append(" bytes (CRC ").append(CodingFile.crc16(hex)).append(")\n").append(hex);
                    }
                    String text = summary.toString();
                    ui.post(() -> {
                        if (session != null) return;
                        started = VehicleCheck.timestamp();
                        reportStatus = "Loaded offline file.";
                        activeCapture = loaded;
                        summaryText = text;
                        activeTab = loaded.hasCustom() ? TAB_CUSTOM : TAB_VARIANT;
                        filterBox.setText("");
                        status.setText("Loaded " + (name == null ? "file" : name) + " offline.");
                        renderReportView();
                    });
                } else if (request == REQ_COMPARE_FILE) {
                    String name = queryDisplayName(uri);
                    byte[] raw = readAllBytes(uri, 65536);
                    String diffText;
                    if (CustomComparison.supported(currentSummary) && !CodingFile.looksLikeCodingFile(raw)) {
                        String fileText = new String(raw, StandardCharsets.UTF_8);
                        if (CustomComparison.supported(fileText)) {
                            diffText = CustomComparison.compare(fileText, currentSummary);
                        } else {
                            diffText = compareCaptures(CustomComparison.loadSavedFile(raw, name), currentCap, currentSummary);
                        }
                    } else {
                        diffText = compareCaptures(CustomComparison.loadSavedFile(raw, name), currentCap, currentSummary);
                    }
                    ui.post(() -> {
                        if (session == null && currentSummary.equals(summaryText)) {
                            summaryText = diffText;
                            activeTab = TAB_SUMMARY;
                            renderReportView();
                        }
                    });
                }
            } catch (IOException | RuntimeException e) {
                if (request == REQ_SAVE_REPORT || request == REQ_SAVE_KON || request == REQ_SAVE_CUF) {
                    notifyUser("Could not save file. Try another location.");
                } else {
                    notifyUser("Choose a valid .kon, .cuf, or Diamond Controller report file.");
                }
            }
        }, "report-file").start();
    }

    private static String compareCaptures(Etacs.Capture fileCap, Etacs.Capture curCap, String currentSummary) {
        if (fileCap == null || curCap == null) throw new IllegalArgumentException("No coding data to compare.");
        StringBuilder out = new StringBuilder(currentSummary);
        out.append("\n\n=== File → Current Comparison ===");
        boolean compared = false;
        if (fileCap.hasCustom() && curCap.hasCustom()) {
            out.append("\n\n[Custom]\n")
               .append(EtacsCatalog.formatDiff(EtacsCatalog.Bank.CUSTOM, fileCap.customData, curCap.customData));
            compared = true;
        }
        if (fileCap.hasVariant() && curCap.hasVariant()) {
            out.append("\n\n[Variant]\n")
               .append(EtacsCatalog.formatDiff(EtacsCatalog.Bank.VARIANT, fileCap.variantData, curCap.variantData));
            compared = true;
        }
        if (!compared) throw new IllegalArgumentException("File and current capture do not share a coding bank.");
        return out.toString();
    }

    private void confirmEtacs(Mode mode) {
        if (picker.getSelectedItemPosition() <= 0) {
            status.setText("Choose your OBD adapter first.");
            return;
        }
        boolean full = mode == Mode.ETACS_FULL;
        new android.app.AlertDialog.Builder(this)
                .setTitle(full ? "Read ETACS Variant + Custom" : "Identify ETACS")
                .setMessage("Park with the parking brake on, ignition ON and engine off. Keep the car stationary.\n\n"
                        + (full ? "Opens read-only diagnostic session 10 92, confirms the 8637A640–8637A647 profile, reads Variant (21 B0) and Custom (21 B2) twice each to verify consistency, checks ETACS trouble codes, and decodes all settings. No settings will change."
                        : "Read the module and software identifiers only. No settings will change."))
                .setNegativeButton("Cancel", null)
                .setPositiveButton(full ? "Read ETACS" : "Read ID", (dialog, which) -> startOrCancel(mode))
                .show();
    }

    private void startOrCancel(Mode mode) {
        if (session != null) {
            session.stop(session.mode == Mode.LIVE ? "Live stopped." : "Check cancelled.", null);
            return;
        }
        if (permissionNeeded) { requestPermissions(new String[]{PERMISSION}, 1); return; }
        int index = picker.getSelectedItemPosition() - 1;
        if (index < 0 || index >= devices.size()) { status.setText("Choose your OBD adapter first."); return; }
        started = VehicleCheck.timestamp();
        reportStatus = "";
        activeCapture = null;
        summaryText = "";
        activeTab = TAB_SUMMARY;
        filterBox.setText("");
        session = new Session(devices.get(index), mode);
        renderReportView();
        scroll.setKeepScreenOn(true);
        vehicleActions(false);
        inspectFile.setVisibility(View.GONE);
        settings.setVisibility(View.GONE);
        picker.setVisibility(View.GONE);
        action.setText(mode == Mode.LIVE ? "Stop live" : "Cancel");
        scroll.scrollTo(0, 0);
        status.setText("Connecting over serial Bluetooth…");
        int timeoutMs = mode == Mode.ADAPTER ? 20000 : (mode == Mode.ETACS_FULL ? 60000 : 35000);
        ui.postDelayed(session.timeout, timeoutMs);
        new Thread(session, "adapter-check").start();
    }

    private String interruption() {
        return session != null && session.mode == Mode.LIVE
                ? "Live stopped when the screen closed. Last complete reading shown. Start live to reconnect."
                : "Check interrupted. Please retry.";
    }

    @Override protected void onStop() {
        if (session != null) session.stop(interruption(), null);
        super.onStop();
    }

    private final class Session implements Runnable {
        final BluetoothDevice device;
        final Mode mode;
        volatile BluetoothSocket socket;
        volatile boolean cancelled;
        final Runnable timeout = () -> stop(Probe.Outcome.TIMEOUT.title + ". " + Probe.Outcome.TIMEOUT.advice, null);

        Session(BluetoothDevice device, Mode mode) { this.device = device; this.mode = mode; }

        void close() {
            BluetoothSocket s = socket;
            if (s != null) try { s.close(); } catch (IOException ignored) {}
        }

        void stop(String message, Etacs.Capture cap) {
            if (session != this) return;
            session = null;
            cancelled = true;
            scroll.setKeepScreenOn(false);
            ui.removeCallbacks(timeout);
            new Thread(this::close).start();
            action.setText("Check adapter only");
            inspectFile.setVisibility(View.VISIBLE);
            settings.setVisibility(View.VISIBLE);
            picker.setVisibility(View.VISIBLE);
            vehicleActions(true);
            reportStatus = message;
            if (cap != null && cap.hasCoding()) {
                activeCapture = cap;
            }
            renderReportView();
            status.setText(message);
        }

        void progress(String text) {
            if (session != this) return;
            if (mode == Mode.LIVE && text.contains("\nLive ")) {
                ui.removeCallbacks(timeout);
                ui.postDelayed(timeout, 15000);
                status.setText("Live · sequential readings");
            }
            summaryText = text;
            renderReportView();
        }

        void message(String text) {
            ui.post(() -> { if (session == this) status.setText(text); });
        }

        @Override public void run() {
            String result;
            Etacs.Capture cap = null;
            boolean linked = false;
            try {
                socket = device.createRfcommSocketToServiceRecord(SPP);
                if (cancelled) return;
                socket.connect();
                linked = true;
                if (cancelled) return;
                message("Waiting for Bluetooth startup messages…");
                InputStream in = socket.getInputStream();
                Probe.settle(in);
                if (cancelled) return;
                OutputStream out = socket.getOutputStream();
                Probe.Display display = text -> ui.post(() -> progress(text));
                if (mode == Mode.ADAPTER) {
                    message("Reading adapter…");
                    result = Probe.run(in, out, display, () -> cancelled).summary();
                } else {
                    message("Checking adapter and reading vehicle…");
                    VehicleCheck check = new VehicleCheck(in, out, display, () -> cancelled);
                    result = check.run(mode);
                    cap = check.lastCapture();
                }
            } catch (IOException | SecurityException e) {
                result = linked ? "Incomplete reply. Check power and try again." :
                        "Could not open a Classic serial connection. Check pairing and close other OBD apps.";
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                result = "Check interrupted. Please retry.";
            } finally { close(); }
            final String message = result;
            final Etacs.Capture finalCap = cap;
            ui.post(() -> stop(message, finalCap));
        }
    }
}
