package app.asx.adaptercheck;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.*;
import android.provider.MediaStore;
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
    private static final String VERSION = "1.2.0";
    private static final UUID SPP = UUID.fromString("00001101-0000-1000-8000-00805f9b34fb");
    private static final int NAVY = 0xff102d3b, TEAL = 0xff006857, GRAY = 0xff465e68, MINT = 0xffdef2ed;
    private static final int AMBER_BG = 0xfffff3dc, AMBER_TEXT = 0xff8a4b00, RUST = 0xff9e321a, CARD_BG = 0xffffffff;
    private static final int RUST_BG = 0xfffdebe7, BORDER = 0xffcfdce0;
    private static final String PERMISSION = Manifest.permission.BLUETOOTH_CONNECT;
    private static final int REQ_SAVE_REPORT = 2;
    private static final int REQ_COMPARE_FILE = 3;
    private static final int REQ_SAVE_KON = 4;
    private static final int REQ_SAVE_CUF = 5;
    private static final int REQ_LOAD_FILE = 6;
    private static final int REQ_RESTORE_FILE = 7;
    private static final int TAB_SUMMARY = 0, TAB_CUSTOM = 1, TAB_VARIANT = 2;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final List<BluetoothDevice> devices = new ArrayList<>();
    private LinearLayout column, tabRow, stagedBox, editorList, diagPanel;
    private TextView status, report, stagedLabel;
    private EditText filterBox;
    private CheckBox modifiedOnlyBox;
    private Button action, copy, settings, save, saveKon, saveCuf, compare, inspectFile, restoreFile;
    private Button writeCustomBtn, writeVariantBtn, resetEditsBtn, clearDtcBtn, toggleRawBtn;
    private Button tabSummary, tabCustom, tabVariant;
    private ScrollView scroll;
    private final List<Button> actions = new ArrayList<>();
    private String started = "", reportStatus = "", summaryText = "";
    private byte[] pendingBytes;
    private boolean pendingExportOriginal;
    private int pendingExportReq;
    private Etacs.Capture activeCapture;
    private MultiEcuScan.Report activeHealthReport;
    private VehicleCheck.TelemetryFrame activeTelemetry;
    private boolean showRawLog;
    private byte[] stagedCustom = new byte[0];
    private byte[] stagedVariant = new byte[0];
    private boolean liveSessionCapture;
    private boolean exportedKon, exportedCuf;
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

    private GradientDrawable borderedPanel(int fill, int stroke) {
        GradientDrawable shape = panel(fill);
        shape.setStroke(dp(1), stroke);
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

    private Button makeButton(String text, int bg, int fg, View.OnClickListener listener) {
        Button b = new Button(this);
        b.setAllCaps(false); b.setText(text); b.setTextSize(15); b.setMinHeight(dp(48));
        b.setTextColor(fg);
        b.setBackground(panel(bg));
        b.setOnClickListener(listener);
        return b;
    }

    private Button button(String text, boolean primary, View.OnClickListener listener) {
        Button b = makeButton(text, primary ? TEAL : MINT, primary ? Color.WHITE : TEAL, listener);
        add(b, 10);
        return b;
    }

    private Button tabButton(String text, int tabIndex) {
        Button b = makeButton(text, MINT, TEAL, v -> {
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
            WindowInsetsController ctrl = getWindow().getInsetsController();
            if (ctrl != null) {
                ctrl.setSystemBarsAppearance(
                        WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS,
                        WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS);
            }
        }
        column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setPadding(dp(20), dp(22), dp(20), dp(36));
        scroll.addView(column);
        setContentView(scroll);

        label("DIAMOND CONTROLLER   /   " + VERSION, 12, TEAL, true, 0);
        label("ASX ETACS editor", 28, NAVY, true, 4);
        label("Park safely with ignition ON and engine off. Save .kon and .cuf backups before writing any ETACS change.", 15, GRAY, false, 8);
        label("Paired device", 15, NAVY, true, 18);

        picker = new Spinner(this);
        picker.setMinimumHeight(dp(52)); picker.setBackground(panel(Color.WHITE));
        picker.setPrompt("Choose your OBD adapter");
        add(picker, 6);

        action = button("Check adapter only", true, v -> startOrCancel(Mode.ADAPTER, null));
        actions.add(button("Read ETACS Variant + Custom", true, v -> confirmEtacsRead(Mode.ETACS_FULL)));
        actions.add(button("Scan all ECUs (read-only)", false, v -> confirmHealthScan()));
        actions.add(button("Read snapshot", false, v -> startOrCancel(Mode.SNAPSHOT, null)));
        actions.add(button("Start live", false, v -> chooseLivePreset()));
        actions.add(button("Read trouble codes (03 / 07 / 0A)", false, v -> startOrCancel(Mode.CODES, null)));
        actions.add(button("Identify ETACS", false, v -> confirmEtacsRead(Mode.ETACS)));
        restoreFile = button("Restore backup (.kon / .cuf)", false, v -> openDocument(REQ_RESTORE_FILE));
        actions.add(restoreFile);
        clearDtcBtn = button("Clear ETACS trouble codes", false, v -> confirmClearEtacsDtcs());
        actions.add(clearDtcBtn);
        inspectFile = button("Inspect / edit saved file offline", false, v -> openDocument(REQ_LOAD_FILE));
        settings = button("Bluetooth settings", false, v -> {
            try { startActivity(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS)); }
            catch (ActivityNotFoundException e) { status.setText("Open Bluetooth settings on your phone."); }
        });

        status = label("", 16, NAVY, true, 16);

        // Staged changes banner (appears whenever Custom or Variant has edits)
        stagedBox = new LinearLayout(this);
        stagedBox.setOrientation(LinearLayout.VERTICAL);
        stagedBox.setPadding(dp(14), dp(14), dp(14), dp(14));
        stagedBox.setBackground(borderedPanel(AMBER_BG, AMBER_TEXT));
        stagedLabel = new TextView(this);
        stagedLabel.setTextSize(15);
        stagedLabel.setTextColor(AMBER_TEXT);
        stagedLabel.setTypeface(Typeface.DEFAULT_BOLD);
        stagedBox.addView(stagedLabel);

        LinearLayout.LayoutParams btnLp = new LinearLayout.LayoutParams(-1, -2);
        btnLp.topMargin = dp(8);
        writeCustomBtn = makeButton("Write Custom changes to car", TEAL, Color.WHITE,
                v -> requestWrite(EtacsCatalog.Bank.CUSTOM, stagedCustom, false, null));
        stagedBox.addView(writeCustomBtn, btnLp);
        writeVariantBtn = makeButton("Write Variant changes to car (reboots ETACS)", RUST, Color.WHITE,
                v -> requestWrite(EtacsCatalog.Bank.VARIANT, stagedVariant, false, null));
        stagedBox.addView(writeVariantBtn, btnLp);
        resetEditsBtn = makeButton("Reset staged changes", Color.WHITE, NAVY, v -> resetStagedChanges());
        stagedBox.addView(resetEditsBtn, btnLp);
        add(stagedBox, 10);

        tabRow = new LinearLayout(this);
        tabRow.setOrientation(LinearLayout.HORIZONTAL);
        tabSummary = tabButton("Summary", TAB_SUMMARY);
        tabCustom = tabButton("Custom", TAB_CUSTOM);
        tabVariant = tabButton("Variant", TAB_VARIANT);
        add(tabRow, 10);

        filterBox = new EditText(this);
        filterBox.setHint("Search settings (e.g. mirror, wiper, drl, lock…)");
        filterBox.setSingleLine(true);
        filterBox.setTextSize(15);
        filterBox.setTextColor(NAVY);
        filterBox.setPadding(dp(14), dp(12), dp(14), dp(12));
        filterBox.setBackground(panel(Color.WHITE));
        filterBox.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                if (activeTab != TAB_SUMMARY) renderEditorList();
            }
        });
        add(filterBox, 8);

        modifiedOnlyBox = new CheckBox(this);
        modifiedOnlyBox.setText("Show modified settings only");
        modifiedOnlyBox.setTextColor(NAVY);
        modifiedOnlyBox.setOnCheckedChangeListener((btn, checked) -> {
            if (activeTab != TAB_SUMMARY) renderEditorList();
        });
        add(modifiedOnlyBox, 4);

        editorList = new LinearLayout(this);
        editorList.setOrientation(LinearLayout.VERTICAL);
        add(editorList, 6);

        toggleRawBtn = makeButton("Show raw log", MINT, TEAL, v -> {
            showRawLog = !showRawLog;
            renderReportView();
        });
        toggleRawBtn.setTextSize(13);
        toggleRawBtn.setMinHeight(dp(40));
        add(toggleRawBtn, 8);

        diagPanel = new LinearLayout(this);
        diagPanel.setOrientation(LinearLayout.VERTICAL);
        add(diagPanel, 6);

        report = label("", 14, 0xffb3f6e5, false, 8);
        report.setTypeface(Typeface.MONOSPACE);
        report.setPadding(dp(16), dp(16), dp(16), dp(16));
        report.setBackground(panel(NAVY));
        report.setTextIsSelectable(true);

        saveKon = button("Save Variant backup (.kon)", false,
                v -> exportCodingBackup(true, liveSessionCapture && !exportedKon));
        saveCuf = button("Save Custom backup (.cuf)", false,
                v -> exportCodingBackup(false, liveSessionCapture && !exportedCuf));
        copy = button("Copy results", false, v -> {
            ClipboardManager cm = getSystemService(ClipboardManager.class);
            cm.setPrimaryClip(ClipData.newPlainText("Diamond Controller " + VERSION, fullReportText()));
            if (Build.VERSION.SDK_INT < 33) Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show();
        });
        save = button("Save text report", false, v -> exportTextReport());
        compare = button("Compare with saved file", false, v -> openDocument(REQ_COMPARE_FILE));
        label("Writes require 0 RPM, 0 km/h, 11.5–15.5 V battery, and verified backups. Variant writes reboot ETACS and reset Custom coding.", 13, GRAY, false, 16);

        if (saved != null) {
            started = saved.getString("started", "");
            reportStatus = saved.getString("reportStatus", "");
            summaryText = saved.getString("summaryText", "");
            activeTab = saved.getInt("activeTab", TAB_SUMMARY);
            liveSessionCapture = saved.getBoolean("liveCap", false);
            exportedKon = saved.getBoolean("expKon", false);
            exportedCuf = saved.getBoolean("expCuf", false);
            pendingExportOriginal = saved.getBoolean("pendExpOrig", false);
            pendingExportReq = saved.getInt("pendExpReq", 0);
            showRawLog = saved.getBoolean("showRawLog", false);
            filterBox.setText(saved.getString("filter", ""));
            modifiedOnlyBox.setChecked(saved.getBoolean("modOnly", false));
            activeCapture = restoreCapture(saved);
            String sc = saved.getString("stagedCus", "");
            String sv = saved.getString("stagedVar", "");
            stagedCustom = sc.isEmpty() ? new byte[0] : EtacsCatalog.parseHex(sc);
            stagedVariant = sv.isEmpty() ? new byte[0] : EtacsCatalog.parseHex(sv);
            status.setText(saved.getString("status", ""));
        }
        renderReportView();
    }

    private void loadCaptureIntoEditor(Etacs.Capture cap, boolean isLive, boolean resetBackupFlags) {
        activeCapture = cap;
        liveSessionCapture = isLive;
        if (resetBackupFlags) {
            exportedKon = false;
            exportedCuf = false;
        }
        stagedCustom = (cap != null && cap.hasCustom()) ? Arrays.copyOf(cap.customData, cap.customData.length) : new byte[0];
        stagedVariant = (cap != null && cap.hasVariant()) ? Arrays.copyOf(cap.variantData, cap.variantData.length) : new byte[0];
    }

    private void resetStagedChanges() {
        if (activeCapture == null) return;
        stagedCustom = activeCapture.hasCustom() ? Arrays.copyOf(activeCapture.customData, activeCapture.customData.length) : new byte[0];
        stagedVariant = activeCapture.hasVariant() ? Arrays.copyOf(activeCapture.variantData, activeCapture.variantData.length) : new byte[0];
        modifiedOnlyBox.setChecked(false);
        renderReportView();
        Toast.makeText(this, "Staged changes reset to baseline.", Toast.LENGTH_SHORT).show();
    }

    private boolean hasCustomEdits() {
        return activeCapture != null && activeCapture.hasCustom()
                && stagedCustom.length == activeCapture.customData.length
                && !Arrays.equals(activeCapture.customData, stagedCustom);
    }

    private boolean hasVariantEdits() {
        return activeCapture != null && activeCapture.hasVariant()
                && stagedVariant.length == activeCapture.variantData.length
                && !Arrays.equals(activeCapture.variantData, stagedVariant);
    }

    private void renderReportView() {
        boolean hasCapture = activeCapture != null && activeCapture.hasCoding();
        boolean idle = session == null;
        boolean showTabs = idle && hasCapture;
        tabRow.setVisibility(showTabs ? View.VISIBLE : View.GONE);

        if (showTabs) {
            int customCount = activeCapture.hasCustom() ? EtacsCatalog.decode(EtacsCatalog.Bank.CUSTOM, stagedCustom).size() : 0;
            int variantCount = activeCapture.hasVariant() ? EtacsCatalog.decode(EtacsCatalog.Bank.VARIANT, stagedVariant).size() : 0;
            int customMod = hasCustomEdits() ? EtacsCatalog.countChangedFields(EtacsCatalog.Bank.CUSTOM, activeCapture.customData, stagedCustom) : 0;
            int variantMod = hasVariantEdits() ? EtacsCatalog.countChangedFields(EtacsCatalog.Bank.VARIANT, activeCapture.variantData, stagedVariant) : 0;
            tabCustom.setVisibility(activeCapture.hasCustom() ? View.VISIBLE : View.GONE);
            tabVariant.setVisibility(activeCapture.hasVariant() ? View.VISIBLE : View.GONE);
            tabCustom.setText(customMod > 0 ? "Custom (" + customMod + "*)" : "Custom (" + customCount + ")");
            tabVariant.setText(variantMod > 0 ? "Variant (" + variantMod + "*)" : "Variant (" + variantCount + ")");
            if (activeTab == TAB_CUSTOM && !activeCapture.hasCustom()) activeTab = TAB_SUMMARY;
            if (activeTab == TAB_VARIANT && !activeCapture.hasVariant()) activeTab = TAB_SUMMARY;
            styleTab(tabSummary, activeTab == TAB_SUMMARY);
            styleTab(tabCustom, activeTab == TAB_CUSTOM);
            styleTab(tabVariant, activeTab == TAB_VARIANT);
        } else {
            activeTab = TAB_SUMMARY;
        }

        // Staged banner
        boolean cusEdits = idle && hasCustomEdits();
        boolean varEdits = idle && hasVariantEdits();
        stagedBox.setVisibility((cusEdits || varEdits) ? View.VISIBLE : View.GONE);
        if (cusEdits || varEdits) {
            int cMod = cusEdits ? EtacsCatalog.countChangedFields(EtacsCatalog.Bank.CUSTOM, activeCapture.customData, stagedCustom) : 0;
            int vMod = varEdits ? EtacsCatalog.countChangedFields(EtacsCatalog.Bank.VARIANT, activeCapture.variantData, stagedVariant) : 0;
            StringBuilder sb = new StringBuilder("Staged changes · ");
            if (cMod > 0) sb.append(cMod).append(" Custom");
            if (cMod > 0 && vMod > 0) sb.append(", ");
            if (vMod > 0) sb.append(vMod).append(" Variant");
            if (liveSessionCapture) {
                sb.append("\nBackups: ");
                if (activeCapture.hasVariant()) sb.append(".kon ").append(exportedKon ? "saved" : "REQUIRED");
                if (activeCapture.hasVariant() && activeCapture.hasCustom()) sb.append(" · ");
                if (activeCapture.hasCustom()) sb.append(".cuf ").append(exportedCuf ? "saved" : "REQUIRED");
            }
            stagedLabel.setText(sb.toString());
            writeCustomBtn.setVisibility(cusEdits ? View.VISIBLE : View.GONE);
            writeVariantBtn.setVisibility(varEdits ? View.VISIBLE : View.GONE);
        }

        boolean showEditor = showTabs && activeTab != TAB_SUMMARY;
        filterBox.setVisibility(showEditor ? View.VISIBLE : View.GONE);
        modifiedOnlyBox.setVisibility(showEditor ? View.VISIBLE : View.GONE);
        editorList.setVisibility(showEditor ? View.VISIBLE : View.GONE);

        boolean hasVisualCards = !showEditor && (activeTelemetry != null || activeHealthReport != null);
        toggleRawBtn.setVisibility(hasVisualCards ? View.VISIBLE : View.GONE);
        if (hasVisualCards) {
            toggleRawBtn.setText(showRawLog ? "Show visual cards" : "Show raw log");
        }

        if (showEditor) {
            diagPanel.setVisibility(View.GONE);
            diagPanel.removeAllViews();
            report.setVisibility(View.GONE);
            renderEditorList();
        } else if (hasVisualCards && !showRawLog) {
            editorList.removeAllViews();
            diagPanel.setVisibility(View.VISIBLE);
            renderDiagPanel();
            report.setVisibility(View.GONE);
        } else {
            editorList.removeAllViews();
            diagPanel.setVisibility(View.GONE);
            diagPanel.removeAllViews();
            report.setText(summaryText);
            report.setVisibility(summaryText.isEmpty() ? View.GONE : View.VISIBLE);
        }

        boolean idleWithReport = idle && !summaryText.isEmpty();
        save.setVisibility(idleWithReport ? View.VISIBLE : View.GONE);
        copy.setVisibility(idleWithReport ? View.VISIBLE : View.GONE);
        saveKon.setVisibility(idle && activeCapture != null && activeCapture.hasVariant() ? View.VISIBLE : View.GONE);
        saveCuf.setVisibility(idle && activeCapture != null && activeCapture.hasCustom() ? View.VISIBLE : View.GONE);
        if (activeCapture != null && activeCapture.hasVariant()) {
            saveKon.setText(liveSessionCapture && !exportedKon
                    ? "Save original Variant backup (.kon)"
                    : (hasVariantEdits() ? "Export edited Variant (.kon)"
                    : (exportedKon ? "Save Variant backup (.kon) ✓" : "Save Variant backup (.kon)")));
        }
        if (activeCapture != null && activeCapture.hasCustom()) {
            saveCuf.setText(liveSessionCapture && !exportedCuf
                    ? "Save original Custom backup (.cuf)"
                    : (hasCustomEdits() ? "Export edited Custom (.cuf)"
                    : (exportedCuf ? "Save Custom backup (.cuf) ✓" : "Save Custom backup (.cuf)")));
        }
        boolean canCompare = idleWithReport && (CustomComparison.supported(summaryText) || hasCapture);
        compare.setVisibility(canCompare ? View.VISIBLE : View.GONE);
    }

    private void renderDiagPanel() {
        diagPanel.removeAllViews();
        if (activeTelemetry != null) {
            renderTelemetryCards(activeTelemetry);
        } else if (activeHealthReport != null) {
            renderHealthCards(activeHealthReport);
        }
    }

    private void renderTelemetryCards(VehicleCheck.TelemetryFrame frame) {
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.VERTICAL);
        header.setPadding(dp(14), dp(12), dp(14), dp(12));
        header.setBackground(borderedPanel(frame.voltageWarn ? AMBER_BG : MINT, frame.voltageWarn ? RUST : TEAL));
        TextView headTitle = new TextView(this);
        String badge = !frame.live ? "SNAPSHOT"
                : (frame.extended ? "LIVE EXTENDED · #" + frame.sampleNumber : "LIVE CORE · #" + frame.sampleNumber);
        headTitle.setText(badge + "   " + shortTime(frame.timestamp));
        headTitle.setTextSize(13);
        headTitle.setTypeface(Typeface.DEFAULT_BOLD);
        headTitle.setTextColor(frame.voltageWarn ? RUST : TEAL);
        header.addView(headTitle);
        if (frame.voltageWarn) {
            TextView warnTxt = new TextView(this);
            warnTxt.setText("Voltage outside 12–15 V. Verify with a meter.");
            warnTxt.setTextSize(13);
            warnTxt.setTextColor(RUST);
            warnTxt.setPadding(0, dp(3), 0, 0);
            header.addView(warnTxt);
        }
        diagPanel.addView(header, new LinearLayout.LayoutParams(-1, -2));

        List<VehicleCheck.TelemetryItem> items = frame.items;
        for (int i = 0; i < items.size(); i += 2) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(-1, -2);
            rowLp.topMargin = dp(8);

            View left = buildTelemetryCard(items.get(i));
            LinearLayout.LayoutParams leftLp = new LinearLayout.LayoutParams(0, -1, 1f);
            row.addView(left, leftLp);

            if (i + 1 < items.size()) {
                View right = buildTelemetryCard(items.get(i + 1));
                LinearLayout.LayoutParams rightLp = new LinearLayout.LayoutParams(0, -1, 1f);
                rightLp.leftMargin = dp(8);
                row.addView(right, rightLp);
            } else {
                View spacer = new View(this);
                LinearLayout.LayoutParams spLp = new LinearLayout.LayoutParams(0, 1, 1f);
                spLp.leftMargin = dp(8);
                row.addView(spacer, spLp);
            }
            diagPanel.addView(row, rowLp);
        }
    }

    private View buildTelemetryCard(VehicleCheck.TelemetryItem item) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(12), dp(10), dp(12), dp(10));
        card.setBackground(borderedPanel(item.warn ? RUST_BG : CARD_BG, item.warn ? RUST : BORDER));

        TextView lbl = new TextView(this);
        lbl.setText(item.label.toUpperCase(Locale.ROOT));
        lbl.setTextSize(11);
        lbl.setTypeface(Typeface.DEFAULT_BOLD);
        lbl.setTextColor(item.warn ? RUST : GRAY);
        card.addView(lbl);

        TextView val = new TextView(this);
        val.setText(item.value);
        val.setTextSize(item.value.length() > 22 ? 14 : 18);
        val.setTypeface(Typeface.DEFAULT_BOLD);
        val.setTextColor(item.warn ? RUST : NAVY);
        val.setPadding(0, dp(4), 0, 0);
        card.addView(val);
        return card;
    }

    private void renderHealthCards(MultiEcuScan.Report health) {
        boolean hasFaults = health.totalDtcs > 0;
        LinearLayout banner = new LinearLayout(this);
        banner.setOrientation(LinearLayout.VERTICAL);
        banner.setPadding(dp(14), dp(12), dp(14), dp(12));
        banner.setBackground(borderedPanel(hasFaults ? AMBER_BG : MINT, hasFaults ? AMBER_TEXT : TEAL));

        TextView headline = new TextView(this);
        headline.setText(health.headline());
        headline.setTextSize(16);
        headline.setTypeface(Typeface.DEFAULT_BOLD);
        headline.setTextColor(hasFaults ? AMBER_TEXT : TEAL);
        banner.addView(headline);

        TextView sub = new TextView(this);
        String subText = "Read-only diagnostic scan · " + shortTime(health.timestamp);
        if (health.hasCodingDtcs) {
            subText += "\nCodes marked [coding] are commonly triggered by ETACS Variant coding changes.";
        }
        sub.setText(subText);
        sub.setTextSize(13);
        sub.setTextColor(GRAY);
        sub.setPadding(0, dp(3), 0, 0);
        banner.addView(sub);
        diagPanel.addView(banner, new LinearLayout.LayoutParams(-1, -2));

        List<String> absentNames = new ArrayList<>();
        for (MultiEcuScan.ModuleResult mod : health.modules) {
            if (!mod.responded()) {
                absentNames.add(mod.name + " (" + mod.txId + "→" + mod.rxId + ")");
                continue;
            }
            diagPanel.addView(buildModuleCard(mod));
        }

        if (!absentNames.isEmpty()) {
            LinearLayout footer = new LinearLayout(this);
            footer.setOrientation(LinearLayout.VERTICAL);
            footer.setPadding(dp(14), dp(12), dp(14), dp(12));
            footer.setBackground(borderedPanel(0xffeef3f5, BORDER));
            LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(-1, -2);
            flp.topMargin = dp(10);
            footer.setLayoutParams(flp);

            TextView fTitle = new TextView(this);
            fTitle.setText("No reply on CAN (" + absentNames.size() + " — not fitted or asleep)");
            fTitle.setTextSize(13);
            fTitle.setTypeface(Typeface.DEFAULT_BOLD);
            fTitle.setTextColor(GRAY);
            footer.addView(fTitle);

            TextView fList = new TextView(this);
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < absentNames.size(); i++) {
                if (i > 0) sb.append(" · ");
                sb.append(absentNames.get(i));
            }
            fList.setText(sb.toString());
            fList.setTextSize(12);
            fList.setTextColor(GRAY);
            fList.setPadding(0, dp(4), 0, 0);
            footer.addView(fList);
            diagPanel.addView(footer);
        }
    }

    private View buildModuleCard(MultiEcuScan.ModuleResult mod) {
        boolean isFault = mod.status == MultiEcuScan.Status.FAULT;
        boolean isErr = mod.status == MultiEcuScan.Status.ERROR;
        int stroke = isFault ? RUST : (isErr ? AMBER_TEXT : BORDER);
        int fill = isFault ? RUST_BG : CARD_BG;

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(14), dp(12), dp(14), dp(12));
        card.setBackground(borderedPanel(fill, stroke));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(8);
        card.setLayoutParams(lp);

        LinearLayout topRow = new LinearLayout(this);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView nameView = new TextView(this);
        nameView.setText(mod.name);
        nameView.setTextSize(15);
        nameView.setTypeface(Typeface.DEFAULT_BOLD);
        nameView.setTextColor(NAVY);
        topRow.addView(nameView, new LinearLayout.LayoutParams(0, -2, 1f));

        TextView badge = new TextView(this);
        String badgeText = isFault
                ? mod.dtcs.size() + (mod.dtcs.size() == 1 ? " FAULT" : " FAULTS")
                : (isErr ? "READ ERR" : "OK");
        badge.setText(badgeText);
        badge.setTextSize(12);
        badge.setTypeface(Typeface.DEFAULT_BOLD);
        badge.setTextColor(isFault ? Color.WHITE : (isErr ? AMBER_TEXT : TEAL));
        badge.setPadding(dp(10), dp(4), dp(10), dp(4));
        badge.setBackground(panel(isFault ? RUST : (isErr ? AMBER_BG : MINT)));
        topRow.addView(badge, new LinearLayout.LayoutParams(-2, -2));
        card.addView(topRow);

        StringBuilder meta = new StringBuilder();
        if (!mod.txId.isEmpty() && !mod.rxId.isEmpty()) {
            meta.append(mod.txId).append(" → ").append(mod.rxId);
        }
        if (!mod.partNumber.isEmpty()) {
            if (meta.length() > 0) meta.append("  ·  ");
            meta.append(mod.partNumber);
        }
        if (!mod.detail.isEmpty()) {
            if (meta.length() > 0) meta.append("  ·  ");
            meta.append(mod.detail);
        }
        if (meta.length() > 0) {
            TextView metaView = new TextView(this);
            metaView.setText(meta.toString());
            metaView.setTextSize(12);
            metaView.setTextColor(GRAY);
            metaView.setPadding(0, dp(3), 0, 0);
            card.addView(metaView);
        }

        for (EtacsDtc.Entry dtc : mod.dtcs) {
            LinearLayout dtcBox = new LinearLayout(this);
            dtcBox.setOrientation(LinearLayout.VERTICAL);
            dtcBox.setPadding(dp(10), dp(8), dp(10), dp(8));
            dtcBox.setBackground(borderedPanel(CARD_BG, dtc.codingRelated ? AMBER_TEXT : BORDER));
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(-1, -2);
            dlp.topMargin = dp(6);
            dtcBox.setLayoutParams(dlp);

            TextView codeLine = new TextView(this);
            StringBuilder cl = new StringBuilder(dtc.code).append("  (").append(dtc.stateLabel);
            if (dtc.status >= 0) cl.append(String.format(Locale.ROOT, ", 0x%02X", dtc.status));
            cl.append(')');
            if (dtc.codingRelated) cl.append("  [coding]");
            codeLine.setText(cl.toString());
            codeLine.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
            codeLine.setTextSize(13);
            codeLine.setTextColor(dtc.codingRelated ? AMBER_TEXT : RUST);
            dtcBox.addView(codeLine);

            TextView descLine = new TextView(this);
            descLine.setText(dtc.description);
            descLine.setTextSize(13);
            descLine.setTextColor(NAVY);
            descLine.setPadding(0, dp(2), 0, 0);
            dtcBox.addView(descLine);
            card.addView(dtcBox);
        }
        return card;
    }

    private static String shortTime(String ts) {
        if (ts == null || ts.length() < 19) return ts == null ? "" : ts;
        return ts.substring(11, 19);
    }

    private void renderEditorList() {
        editorList.removeAllViews();
        if (activeCapture == null) return;
        EtacsCatalog.Bank bank = activeTab == TAB_CUSTOM ? EtacsCatalog.Bank.CUSTOM : EtacsCatalog.Bank.VARIANT;
        byte[] base = bank == EtacsCatalog.Bank.CUSTOM ? activeCapture.customData : activeCapture.variantData;
        byte[] current = bank == EtacsCatalog.Bank.CUSTOM ? stagedCustom : stagedVariant;
        if (base.length == 0 || current.length == 0) return;

        String needle = filterBox.getText().toString().trim().toLowerCase(Locale.ROOT);
        String[] terms = needle.isEmpty() ? new String[0] : needle.split("\\s+");
        boolean onlyMod = modifiedOnlyBox.isChecked();

        int shown = 0;
        for (EtacsCatalog.Field field : EtacsCatalog.fieldsFor(bank)) {
            if (!field.fits(current)) continue;
            int origCode = field.readCode(base);
            int curCode = field.readCode(current);
            boolean modified = origCode != curCode;
            if (onlyMod && !modified) continue;

            String curLabel = field.labelFor(curCode);
            String origLabel = field.labelFor(origCode);
            if (terms.length > 0) {
                String hay = (field.name + " " + curLabel + " " + origLabel + " " + field.positionTag() + " " + field.warning)
                        .toLowerCase(Locale.ROOT);
                boolean match = true;
                for (String t : terms) {
                    if (!hay.contains(t)) { match = false; break; }
                }
                if (!match) continue;
            }
            editorList.addView(buildSettingCard(field, origCode, curCode, modified));
            shown++;
        }

        if (shown == 0) {
            TextView empty = new TextView(this);
            empty.setText(onlyMod ? "No modified settings in this bank." : "No settings match your filter.");
            empty.setTextColor(GRAY);
            empty.setPadding(dp(8), dp(14), dp(8), dp(14));
            editorList.addView(empty);
        }
    }

    private View buildSettingCard(EtacsCatalog.Field field, int origCode, int curCode, boolean modified) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(14), dp(12), dp(14), dp(12));
        card.setBackground(borderedPanel(modified ? AMBER_BG : CARD_BG, modified ? AMBER_TEXT : 0xffcfdce0));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(8);
        card.setLayoutParams(lp);

        TextView title = new TextView(this);
        title.setText(field.name);
        title.setTextSize(15);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(NAVY);
        card.addView(title);

        TextView value = new TextView(this);
        String valText = modified
                ? "MODIFIED: " + field.labelFor(origCode) + "  →  " + field.labelFor(curCode)
                : field.labelFor(curCode);
        value.setText(valText + "   [" + field.positionTag() + String.format(Locale.ROOT, " = 0x%X]", curCode));
        value.setTextSize(14);
        value.setTextColor(modified ? AMBER_TEXT : TEAL);
        if (modified) value.setTypeface(Typeface.DEFAULT_BOLD);
        value.setPadding(0, dp(3), 0, 0);
        card.addView(value);

        if (!field.warning.isEmpty()) {
            TextView warn = new TextView(this);
            warn.setText("! " + field.warning);
            warn.setTextSize(12);
            warn.setTextColor(RUST);
            warn.setPadding(0, dp(3), 0, 0);
            card.addView(warn);
        }

        card.setOnClickListener(v -> showFieldPicker(field, origCode, curCode));
        return card;
    }

    private void showFieldPicker(EtacsCatalog.Field field, int origCode, int curCode) {
        List<Integer> optionCodes = new ArrayList<>();
        List<String> optionLabels = new ArrayList<>();
        int checkedIndex = -1;
        for (int i = 0; i < field.codes.length; i++) {
            int code = field.codes[i];
            optionCodes.add(code);
            String text = field.labels[i] + String.format(Locale.ROOT, "  (0x%X)", code);
            if (code == origCode) text += "  [original]";
            optionLabels.add(text);
            if (code == curCode) checkedIndex = i;
        }
        if (checkedIndex < 0) {
            checkedIndex = optionCodes.size();
            optionCodes.add(curCode);
            optionLabels.add(field.labelFor(curCode) + String.format(Locale.ROOT, "  (0x%X)  [current]", curCode));
        }

        AlertDialog.Builder dlg = new AlertDialog.Builder(this)
                .setTitle(field.name + " (" + field.positionTag() + ")")
                .setSingleChoiceItems(optionLabels.toArray(new String[0]), checkedIndex, (dialog, which) -> {
                    int chosen = optionCodes.get(which);
                    byte[] target = field.bank == EtacsCatalog.Bank.CUSTOM ? stagedCustom : stagedVariant;
                    field.writeCode(target, chosen);
                    dialog.dismiss();
                    renderReportView();
                })
                .setNegativeButton("Cancel", null);
        if (origCode != curCode) {
            dlg.setNeutralButton("Revert to original", (dialog, which) -> {
                byte[] target = field.bank == EtacsCatalog.Bank.CUSTOM ? stagedCustom : stagedVariant;
                field.writeCode(target, origCode);
                renderReportView();
            });
        }
        dlg.show();
    }

    private void requestWrite(EtacsCatalog.Bank bank, byte[] targetBytes, boolean isRestore, String restorePart) {
        if (picker.getSelectedItemPosition() <= 0) {
            status.setText("Choose your OBD adapter first before writing.");
            scroll.scrollTo(0, 0);
            return;
        }
        boolean isVariant = bank == EtacsCatalog.Bank.VARIANT;

        // Mandatory backup gate for live edits (restoring a verified backup file is already backed up)
        if (!isRestore && liveSessionCapture) {
            if (!isVariant && !exportedCuf) {
                new AlertDialog.Builder(this)
                        .setTitle("Backup required first")
                        .setMessage("Save your original Custom backup (.cuf) before writing Custom changes to ETACS.")
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton("Save Custom (.cuf) now", (d, w) -> exportCodingBackup(false, true))
                        .show();
                return;
            }
            if (isVariant && (!exportedKon || !exportedCuf)) {
                String missing = !exportedKon && !exportedCuf ? "both Variant (.kon) and Custom (.cuf) backups"
                        : (!exportedKon ? "your Variant (.kon) backup" : "your Custom (.cuf) backup");
                boolean saveKonFirst = !exportedKon;
                new AlertDialog.Builder(this)
                        .setTitle("Backups required before Variant write")
                        .setMessage("Writing Variant coding reboots ETACS and resets Custom coding inside the module.\n\nPlease save " + missing + " first.")
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton(saveKonFirst ? "Save Variant (.kon) now" : "Save Custom (.cuf) now",
                                (d, w) -> exportCodingBackup(saveKonFirst, true))
                        .show();
                return;
            }
        }

        String part = isRestore
                ? (restorePart == null ? "" : restorePart)
                : (activeCapture != null ? activeCapture.part : "");
        StringBuilder msg = new StringBuilder();
        msg.append("Park with parking brake ON, ignition ON, engine OFF (0 RPM / 0 km/h), and battery 11.5–15.5 V.\n\n");
        if (!part.isEmpty()) msg.append("Target ETACS: ").append(part).append('\n');
        msg.append("Bank: ").append(isVariant ? "Variant (3B B0)" : "Custom (3B B2)")
           .append(" · ").append(targetBytes.length).append(" bytes (CRC ")
           .append(CodingFile.crc16(EtacsCatalog.toHex(targetBytes))).append(")\n\n");

        if (isRestore) {
            msg.append("Action: Restore full ").append(isVariant ? "Variant (.kon)" : "Custom (.cuf)").append(" backup to ETACS.\n");
            boolean samePart = activeCapture != null
                    && (part.isEmpty() || activeCapture.part.isEmpty() || part.equalsIgnoreCase(activeCapture.part));
            if (samePart && ((isVariant && activeCapture.hasVariant()) || (!isVariant && activeCapture.hasCustom()))) {
                byte[] base = isVariant ? activeCapture.variantData : activeCapture.customData;
                msg.append('\n').append(EtacsCatalog.formatDiff(bank, base, targetBytes)).append('\n');
            }
        } else if (activeCapture != null) {
            byte[] base = isVariant ? activeCapture.variantData : activeCapture.customData;
            msg.append(EtacsCatalog.formatDiff(bank, base, targetBytes)).append('\n');
            List<String> warns = EtacsCatalog.collectModifiedWarnings(bank, base, targetBytes);
            if (!warns.isEmpty()) {
                msg.append("\nGEN2 advisories:\n");
                for (String w : warns) msg.append("• ").append(w).append('\n');
            }
        }

        if (isVariant) {
            msg.append("\nWARNING: Variant write pauses DTC storage, unlocks SecurityAccess, preserves the live 4-byte trailer, writes Variant, and reboots ETACS (11 01). Custom coding inside ETACS may be reset — keep your .cuf backup ready to restore afterward.");
        } else {
            msg.append("\nCustom write sends 3B B2 and immediately verifies by reading 21 B2 back. No ETACS reboot is required.");
        }

        new AlertDialog.Builder(this)
                .setTitle(isRestore
                        ? (isVariant ? "Confirm Variant restore" : "Confirm Custom restore")
                        : (isVariant ? "Confirm Variant write" : "Confirm Custom write"))
                .setMessage(msg.toString())
                .setNegativeButton("Cancel", null)
                .setPositiveButton(isVariant ? "Write Variant" : "Write Custom", (d, w) -> {
                    startOrCancel(isVariant ? Mode.WRITE_VARIANT : Mode.WRITE_CUSTOM,
                            new VehicleCheck.WriteRequest(part, targetBytes));
                })
                .show();
    }

    private String savePreWriteAutoBackup(String vin, String part, EtacsCatalog.Bank bank, byte[] liveData) {
        if (liveData == null || liveData.length == 0) return null;
        String stamp = new java.text.SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date());
        String partTag = (part == null || part.isEmpty()) ? "ETACS" : part.trim().toUpperCase(Locale.ROOT);
        boolean isVariant = bank == EtacsCatalog.Bank.VARIANT;
        String ext = isVariant ? ".kon" : ".cuf";
        String primaryName = "auto-" + partTag + "-" + stamp + ext;
        String primaryPath = saveAutoBackupFile(primaryName, CodingFile.encode(vin, partTag, liveData));

        if (isVariant) {
            Etacs.Capture snap = activeCapture;
            if (snap != null && snap.hasCustom()
                    && (partTag.equals("ETACS") || snap.part.isEmpty() || partTag.equalsIgnoreCase(snap.part))) {
                String cufName = "auto-" + partTag + "-" + stamp + ".cuf";
                String cufPath = saveAutoBackupFile(cufName, CodingFile.encode(
                        (vin != null && !vin.isEmpty()) ? vin : snap.vin, partTag, snap.customData));
                if (primaryPath != null && cufPath != null) {
                    return primaryPath + " + " + cufName;
                }
            }
        }
        return primaryPath;
    }

    private String saveAutoBackupFile(String fileName, byte[] data) {
        if (Build.VERSION.SDK_INT >= 29) {
            ContentResolver cr = getContentResolver();
            ContentValues cv = new ContentValues();
            cv.put(MediaStore.MediaColumns.DISPLAY_NAME, fileName);
            cv.put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream");
            cv.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/DiamondController");
            cv.put(MediaStore.MediaColumns.IS_PENDING, 1);
            Uri uri = null;
            try {
                uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
                if (uri != null) {
                    try (OutputStream out = cr.openOutputStream(uri)) {
                        if (out == null) throw new IOException("Cannot open MediaStore stream");
                        out.write(data);
                    }
                    ContentValues done = new ContentValues();
                    done.put(MediaStore.MediaColumns.IS_PENDING, 0);
                    cr.update(uri, done, null, null);
                    return "Downloads/DiamondController/" + fileName;
                }
            } catch (IOException | RuntimeException e) {
                if (uri != null) {
                    try { cr.delete(uri, null, null); } catch (RuntimeException ignored) {}
                }
            }
        }
        try {
            File extDir = getExternalFilesDir("backups");
            if (extDir != null && (extDir.exists() || extDir.mkdirs())) {
                writeBytes(new File(extDir, fileName), data);
                return "Android/data/" + getPackageName() + "/files/backups/" + fileName;
            }
        } catch (IOException | RuntimeException ignored) {}
        try {
            File dir = new File(getFilesDir(), "backups");
            if (dir.exists() || dir.mkdirs()) {
                writeBytes(new File(dir, fileName), data);
                return "internal/backups/" + fileName;
            }
        } catch (IOException | RuntimeException ignored) {}
        return null;
    }

    private static void writeBytes(File f, byte[] data) throws IOException {
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write(data);
        }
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
        b.putBoolean("liveCap", liveSessionCapture);
        b.putBoolean("expKon", exportedKon);
        b.putBoolean("expCuf", exportedCuf);
        b.putBoolean("pendExpOrig", pendingExportOriginal);
        b.putInt("pendExpReq", pendingExportReq);
        b.putBoolean("showRawLog", showRawLog);
        b.putString("filter", filterBox.getText().toString());
        b.putBoolean("modOnly", modifiedOnlyBox.isChecked());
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
            b.putString("stagedCus", EtacsCatalog.toHex(stagedCustom));
            b.putString("stagedVar", EtacsCatalog.toHex(stagedVariant));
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
                String tail = (address != null && address.length() >= 5)
                        ? address.substring(address.length() - 5)
                        : (address == null ? "unknown" : address);
                labels.add((name == null ? "Unnamed" : name) + "  ·  " + tail);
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
            boolean edited = hasCustomEdits();
            sb.append(edited ? "\n\n=== Decoded Custom (STAGED EDITS — not yet written) ===\n"
                             : "\n\n=== Decoded Custom ===\n");
            if (edited) {
                sb.append(EtacsCatalog.formatDiff(EtacsCatalog.Bank.CUSTOM, activeCapture.customData, stagedCustom))
                  .append("\n\n");
            }
            sb.append(EtacsCatalog.formatDecoded(EtacsCatalog.Bank.CUSTOM, stagedCustom, ""));
        }
        if (activeCapture != null && activeCapture.hasVariant()) {
            boolean edited = hasVariantEdits();
            sb.append(edited ? "\n\n=== Decoded Variant (STAGED EDITS — not yet written) ===\n"
                             : "\n\n=== Decoded Variant ===\n");
            if (edited) {
                sb.append(EtacsCatalog.formatDiff(EtacsCatalog.Bank.VARIANT, activeCapture.variantData, stagedVariant))
                  .append("\n\n");
            }
            sb.append(EtacsCatalog.formatDecoded(EtacsCatalog.Bank.VARIANT, stagedVariant, ""));
        }
        return sb.toString();
    }

    private void exportTextReport() {
        pendingBytes = fullReportText().getBytes(StandardCharsets.UTF_8);
        pendingExportOriginal = false;
        pendingExportReq = REQ_SAVE_REPORT;
        String date = new java.text.SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date());
        createDocument(REQ_SAVE_REPORT, "text/plain", "Diamond-Controller-" + date + ".txt");
    }

    private void exportCodingBackup(boolean variant, boolean forceOriginal) {
        if (activeCapture == null) return;
        boolean edited = variant ? hasVariantEdits() : hasCustomEdits();
        boolean isOriginal = forceOriginal || !edited;
        byte[] data = variant
                ? (isOriginal ? activeCapture.variantData : stagedVariant)
                : (isOriginal ? activeCapture.customData : stagedCustom);
        if (data.length == 0) return;
        pendingBytes = CodingFile.encode(activeCapture.vin, activeCapture.part, data);
        pendingExportOriginal = isOriginal;
        pendingExportReq = variant ? REQ_SAVE_KON : REQ_SAVE_CUF;
        String date = new java.text.SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date());
        String partTag = activeCapture.part.isEmpty() ? "ETACS" : activeCapture.part;
        String suffix = isOriginal ? "" : "-edited";
        String ext = variant ? ".kon" : ".cuf";
        createDocument(pendingExportReq, "application/octet-stream",
                "ETACS-" + partTag + "-" + date + suffix + ext);
    }

    private byte[] rebuildExportBytes(int request, boolean wasOriginal) {
        if (request == REQ_SAVE_REPORT) {
            return summaryText.isEmpty() ? null : fullReportText().getBytes(StandardCharsets.UTF_8);
        }
        if (activeCapture == null) return null;
        if (request == REQ_SAVE_KON && activeCapture.hasVariant()) {
            byte[] data = wasOriginal ? activeCapture.variantData : stagedVariant;
            return data.length == 0 ? null : CodingFile.encode(activeCapture.vin, activeCapture.part, data);
        }
        if (request == REQ_SAVE_CUF && activeCapture.hasCustom()) {
            byte[] data = wasOriginal ? activeCapture.customData : stagedCustom;
            return data.length == 0 ? null : CodingFile.encode(activeCapture.vin, activeCapture.part, data);
        }
        return null;
    }

    private void createDocument(int reqCode, String mime, String title) {
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType(mime)
                .putExtra(Intent.EXTRA_TITLE, title);
        try { startActivityForResult(intent, reqCode); }
        catch (ActivityNotFoundException e) {
            pendingBytes = null;
            pendingExportOriginal = false;
            pendingExportReq = 0;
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
        boolean wasOriginal = pendingExportOriginal && (pendingExportReq == request || pendingExportReq == 0);
        pendingBytes = null;
        pendingExportOriginal = false;
        pendingExportReq = 0;
        if (result != RESULT_OK || data == null || data.getData() == null) return;
        if ((request == REQ_SAVE_REPORT || request == REQ_SAVE_KON || request == REQ_SAVE_CUF) && exportData == null) {
            exportData = rebuildExportBytes(request, wasOriginal);
            if (exportData == null) {
                Toast.makeText(this, "Could not save file: session data expired. Please retry.", Toast.LENGTH_LONG).show();
                return;
            }
        }
        final byte[] bytesToWrite = exportData;
        final boolean originalSaved = wasOriginal;
        Uri uri = data.getData();
        String currentSummary = summaryText;
        Etacs.Capture currentCap = activeCapture;
        new Thread(() -> {
            try {
                if (request == REQ_SAVE_REPORT || request == REQ_SAVE_KON || request == REQ_SAVE_CUF) {
                    try (OutputStream out = getContentResolver().openOutputStream(uri, "wt")) {
                        if (out == null) throw new IOException();
                        out.write(bytesToWrite);
                    }
                    ui.post(() -> {
                        if (request == REQ_SAVE_KON && originalSaved) exportedKon = true;
                        if (request == REQ_SAVE_CUF && originalSaved) exportedCuf = true;
                        renderReportView();
                    });
                    String what = request == REQ_SAVE_KON
                            ? (originalSaved ? "Original Variant backup (.kon) saved" : "Edited Variant (.kon) exported")
                            : request == REQ_SAVE_CUF
                            ? (originalSaved ? "Original Custom backup (.cuf) saved" : "Edited Custom (.cuf) exported")
                            : "Report saved";
                    notifyUser(what);
                } else if (request == REQ_LOAD_FILE) {
                    String name = queryDisplayName(uri);
                    byte[] raw = readAllBytes(uri, 65536);
                    Etacs.Capture loaded = CustomComparison.loadSavedFile(raw, name);
                    String text = formatLoadedFileSummary(loaded, name);
                    ui.post(() -> {
                        if (session != null) return;
                        started = VehicleCheck.timestamp();
                        reportStatus = "Loaded offline file.";
                        activeHealthReport = null;
                        activeTelemetry = null;
                        showRawLog = false;
                        loadCaptureIntoEditor(loaded, false, true);
                        summaryText = text;
                        activeTab = loaded.hasCustom() ? TAB_CUSTOM : TAB_VARIANT;
                        filterBox.setText("");
                        modifiedOnlyBox.setChecked(false);
                        status.setText("Loaded " + (name == null ? "file" : name) + " offline.");
                        renderReportView();
                    });
                } else if (request == REQ_RESTORE_FILE) {
                    String name = queryDisplayName(uri);
                    byte[] raw = readAllBytes(uri, 65536);
                    if (!CodingFile.looksLikeCodingFile(raw)) {
                        notifyUser("Choose a valid .kon (Variant) or .cuf (Custom) backup file.");
                        return;
                    }
                    CodingFile.Record rec = CodingFile.decode(raw);
                    if (!rec.crcValid || !rec.copiesMatch) {
                        notifyUser("Backup file failed CRC or copy integrity check (" + rec.declaredCrc + " vs " + rec.computedCrc + "). Restore blocked.");
                        return;
                    }
                    if (!rec.part.isEmpty() && !EtacsCatalog.supportsPart(rec.part)) {
                        notifyUser("Backup part " + rec.part + " is outside the supported 8637A640–8637A647 catalog.");
                        return;
                    }
                    String lower = name == null ? "" : name.toLowerCase(Locale.ROOT);
                    boolean isVariant = lower.endsWith(".kon")
                            || (!lower.endsWith(".cuf") && rec.coding.length >= EtacsCatalog.MIN_VARIANT_BYTES);
                    EtacsCatalog.Bank bank = isVariant ? EtacsCatalog.Bank.VARIANT : EtacsCatalog.Bank.CUSTOM;
                    ui.post(() -> {
                        if (session != null) return;
                        requestWrite(bank, rec.coding, true, rec.part);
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

    private static String formatLoadedFileSummary(Etacs.Capture loaded, String name) {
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
        return summary.toString();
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

    private void confirmEtacsRead(Mode mode) {
        if (picker.getSelectedItemPosition() <= 0) {
            status.setText("Choose your OBD adapter first.");
            return;
        }
        boolean full = mode == Mode.ETACS_FULL;
        new AlertDialog.Builder(this)
                .setTitle(full ? "Read ETACS Variant + Custom" : "Identify ETACS")
                .setMessage("Park with the parking brake on, ignition ON and engine off. Keep the car stationary.\n\n"
                        + (full ? "Opens diagnostic session 10 92, confirms the 8637A640–8637A647 profile, reads Variant (21 B0) and Custom (21 B2) twice each, checks ETACS DTCs, and opens the interactive editor. No settings will change until you explicitly write."
                        : "Read the module and software identifiers only. No settings will change."))
                .setNegativeButton("Cancel", null)
                .setPositiveButton(full ? "Read ETACS" : "Read ID", (dialog, which) -> startOrCancel(mode, null))
                .show();
    }

    private static boolean isLiveMode(Mode mode) {
        return mode == Mode.LIVE || mode == Mode.LIVE_EXTENDED;
    }

    private void confirmHealthScan() {
        if (picker.getSelectedItemPosition() <= 0) {
            status.setText("Choose your OBD adapter first.");
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("Scan all ECUs (read-only)")
                .setMessage("Park with the parking brake on, ignition ON and engine OFF (0 RPM / 0 km/h).\n\n"
                        + "Reads Engine OBD-II codes (Mode 03 / 07 / 0A) and probes up to 10 Mitsubishi CAN modules "
                        + "(ETACS, Combination Meter, ABS/ASC, 4WD, KOS/Immo, EPS, OSS, AS&G, SAS, Transmission).\n\n"
                        + "Strictly read-only — no coding is modified and no trouble codes are cleared.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Start scan", (dialog, which) -> startOrCancel(Mode.HEALTH_SCAN, null))
                .show();
    }

    private void chooseLivePreset() {
        if (picker.getSelectedItemPosition() <= 0) {
            status.setText("Choose your OBD adapter first.");
            return;
        }
        String[] presets = {
                "Core (4 PIDs · fast) — Voltage, RPM, Coolant, Speed",
                "Extended Engine / Diesel (11 PIDs + Boost) — Adds Load, MAP, Baro, Boost, Intake, Rail, EGR, Cat/DPF"
        };
        new AlertDialog.Builder(this)
                .setTitle("Choose live data preset")
                .setItems(presets, (dialog, which) -> startOrCancel(which == 0 ? Mode.LIVE : Mode.LIVE_EXTENDED, null))
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void confirmClearEtacsDtcs() {
        if (picker.getSelectedItemPosition() <= 0) {
            status.setText("Choose your OBD adapter first.");
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("Clear ETACS trouble codes")
                .setMessage("Park safely with ignition ON and engine off.\n\nThis sends KWP2000 ClearDTC (14 FF 00) to ETACS (620 → 504) and immediately re-reads stored ETACS DTCs.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Clear DTCs", (dialog, which) -> startOrCancel(Mode.CLEAR_ETACS_DTCS, null))
                .show();
    }

    private void startOrCancel(Mode mode, VehicleCheck.WriteRequest writeReq) {
        if (session != null) {
            final Session running = session;
            if (running.mode == Mode.WRITE_CUSTOM || running.mode == Mode.WRITE_VARIANT) {
                new AlertDialog.Builder(this)
                        .setTitle("ETACS write in progress")
                        .setMessage("Interrupting an active ETACS write can cut off CAN frames mid-transfer or leave DTC storage paused until the next ignition cycle.\n\nOnly force-cancel if the adapter is unresponsive.")
                        .setNegativeButton("Keep waiting", null)
                        .setPositiveButton("Force cancel", (d, w) -> running.stop("Write cancelled by user.", null, null, null, null))
                        .show();
                return;
            }
            running.stop(isLiveMode(running.mode) ? "Live stopped." : "Check cancelled.", null, null, null, null);
            return;
        }
        if (permissionNeeded) { requestPermissions(new String[]{PERMISSION}, 1); return; }
        int index = picker.getSelectedItemPosition() - 1;
        if (index < 0 || index >= devices.size()) { status.setText("Choose your OBD adapter first."); return; }
        started = VehicleCheck.timestamp();
        reportStatus = "";
        boolean isWrite = mode == Mode.WRITE_CUSTOM || mode == Mode.WRITE_VARIANT || mode == Mode.CLEAR_ETACS_DTCS;
        if (!isWrite) {
            loadCaptureIntoEditor(null, false, true);
            activeHealthReport = null;
            activeTelemetry = null;
            showRawLog = false;
            filterBox.setText("");
            modifiedOnlyBox.setChecked(false);
        }
        summaryText = "";
        activeTab = TAB_SUMMARY;
        session = new Session(devices.get(index), mode, writeReq);
        renderReportView();
        scroll.setKeepScreenOn(true);
        vehicleActions(false);
        inspectFile.setVisibility(View.GONE);
        settings.setVisibility(View.GONE);
        picker.setVisibility(View.GONE);
        action.setText(isLiveMode(mode) ? "Stop live"
                : ((mode == Mode.WRITE_CUSTOM || mode == Mode.WRITE_VARIANT) ? "Force cancel write" : "Cancel"));
        scroll.scrollTo(0, 0);
        status.setText(isWrite ? "Connecting for ETACS write…" : "Connecting over serial Bluetooth…");
        int timeoutMs = mode == Mode.ADAPTER ? 20000
                : (mode == Mode.WRITE_VARIANT ? 90000
                : (mode == Mode.HEALTH_SCAN ? 75000
                : (mode == Mode.ETACS_FULL || mode == Mode.WRITE_CUSTOM ? 60000 : 35000)));
        ui.postDelayed(session.timeout, timeoutMs);
        new Thread(session, "adapter-check").start();
    }

    private String interruption() {
        return session != null && isLiveMode(session.mode)
                ? "Live stopped when the screen closed. Last complete reading shown. Start live to reconnect."
                : "Check interrupted. Please retry.";
    }

    @Override protected void onStop() {
        if (session != null) session.stop(interruption(), null, null, null, null);
        super.onStop();
    }

    private final class Session implements Runnable {
        final BluetoothDevice device;
        final Mode mode;
        final VehicleCheck.WriteRequest writeReq;
        volatile BluetoothSocket socket;
        volatile boolean cancelled;
        final Runnable timeout = () -> stop(Probe.Outcome.TIMEOUT.title + ". " + Probe.Outcome.TIMEOUT.advice, null, null, null, null);

        Session(BluetoothDevice device, Mode mode, VehicleCheck.WriteRequest writeReq) {
            this.device = device;
            this.mode = mode;
            this.writeReq = writeReq;
        }

        void close() {
            BluetoothSocket s = socket;
            if (s != null) try { s.close(); } catch (IOException ignored) {}
        }

        void stop(String message, Etacs.Capture cap, Etacs.WriteOutcome outcome,
                  MultiEcuScan.Report health, VehicleCheck.TelemetryFrame telemetry) {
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

            if (health != null) {
                activeHealthReport = health;
                activeTelemetry = null;
            }
            if (telemetry != null) {
                activeTelemetry = telemetry;
                activeHealthReport = null;
            }

            if (cap != null && cap.hasCoding()) {
                boolean isWrite = mode == Mode.WRITE_CUSTOM || mode == Mode.WRITE_VARIANT;
                if (isWrite && activeCapture != null && mode == Mode.WRITE_CUSTOM && activeCapture.hasVariant() && !cap.hasVariant()) {
                    // Preserve existing Variant bytes when only Custom was written and read back.
                    cap = new Etacs.Capture(cap.part, cap.software, cap.diagVersion,
                            cap.vin.isEmpty() ? activeCapture.vin : cap.vin,
                            activeCapture.variantData, activeCapture.variantTrailer,
                            cap.customData, cap.dtcs, cap.sourceLabel);
                }
                loadCaptureIntoEditor(cap, true, !isWrite);
            }
            renderReportView();
            status.setText(message);

            if (outcome != null && outcome.ok && outcome.rebooted) {
                new AlertDialog.Builder(MainActivity.this)
                        .setTitle("Variant written & ETACS rebooted")
                        .setMessage("Variant coding was written and ETACS rebooted. Mitsubishi ETACS typically resets Custom coding after a Variant write.\n\nWould you like to restore your saved Custom (.cuf) backup now?")
                        .setNegativeButton("Later", null)
                        .setPositiveButton("Restore Custom (.cuf)", (d, w) -> openDocument(REQ_RESTORE_FILE))
                        .show();
            }
        }

        void onTelemetry(VehicleCheck.TelemetryFrame frame) {
            if (session != this || frame == null) return;
            activeTelemetry = frame;
            renderReportView();
        }

        void progress(String text) {
            if (session != this) return;
            if (isLiveMode(mode) && (text.contains("\nLive ") || text.contains("\nLive Extended "))) {
                ui.removeCallbacks(timeout);
                ui.postDelayed(timeout, mode == Mode.LIVE_EXTENDED ? 25000 : 15000);
                status.setText(mode == Mode.LIVE_EXTENDED
                        ? "Live Extended · engine & diesel sensors"
                        : "Live · sequential readings");
            } else if (mode == Mode.HEALTH_SCAN && text.contains("Scanning ECU ")) {
                ui.removeCallbacks(timeout);
                ui.postDelayed(timeout, 25000);
                status.setText("Multi-ECU read-only scan in progress…");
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
            Etacs.WriteOutcome outcome = null;
            MultiEcuScan.Report health = null;
            VehicleCheck.TelemetryFrame telemetry = null;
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
                    message(writeReq != null ? "Verifying safety gates & writing ETACS…"
                            : (mode == Mode.HEALTH_SCAN ? "Connecting for read-only multi-ECU scan…"
                            : "Checking adapter and reading vehicle…"));
                    VehicleCheck check = new VehicleCheck(in, out, display, () -> cancelled, writeReq, null,
                            MainActivity.this::savePreWriteAutoBackup);
                    check.setTelemetryListener(frame -> ui.post(() -> onTelemetry(frame)));
                    result = check.run(mode);
                    cap = check.lastCapture();
                    outcome = check.lastWriteOutcome();
                    health = check.lastHealthReport();
                    telemetry = check.lastTelemetry();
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
            final Etacs.WriteOutcome finalOutcome = outcome;
            final MultiEcuScan.Report finalHealth = health;
            final VehicleCheck.TelemetryFrame finalTelemetry = telemetry;
            ui.post(() -> stop(message, finalCap, finalOutcome, finalHealth, finalTelemetry));
        }
    }
}
