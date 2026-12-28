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
    private static final String VERSION = "1.1.2";
    private static final UUID SPP = UUID.fromString("00001101-0000-1000-8000-00805f9b34fb");
    private static final int NAVY = 0xff102d3b, TEAL = 0xff006857, GRAY = 0xff465e68, MINT = 0xffdef2ed;
    private static final int AMBER_BG = 0xfffff3dc, AMBER_TEXT = 0xff8a4b00, RUST = 0xff9e321a, CARD_BG = 0xffffffff;
    private static final int RUST_BG = 0xfffdecea;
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
    private final EditorState editor = new EditorState();
    private LinearLayout column, tabRow, stagedBox, editorList;
    private TextView status, report, stagedLabel, inspectionBanner;
    private EditText filterBox;
    private CheckBox modifiedOnlyBox;
    private Button action, copy, settings, save, saveKon, saveCuf, compare, inspectFile, restoreFile;
    private Button writeCustomBtn, writeVariantBtn, resetEditsBtn, clearDtcBtn;
    private Button tabSummary, tabCustom, tabVariant;
    private ScrollView scroll;
    private final List<Button> actions = new ArrayList<>();
    private String started = "", reportStatus = "", summaryText = "";
    private byte[] pendingBytes;
    private boolean pendingExportOriginal;
    private int pendingExportReq;
    private int activeTab = TAB_SUMMARY;
    private Spinner picker;
    private Session session;
    private boolean permissionNeeded;
    private boolean resumed;

    private final WriteSessionHost.Listener writeListener = new WriteSessionHost.Listener() {
        @Override public void onStatus(String text) {
            ui.post(() -> {
                if (resumed && WriteSessionHost.shared().isRunning()) {
                    status.setText(text);
                }
            });
        }

        @Override public void onProgress(String summary) {
            ui.post(() -> {
                if (resumed && WriteSessionHost.shared().isRunning()) {
                    summaryText = summary;
                    renderReportView();
                }
            });
        }

        @Override public void onCompleted(WriteSessionHost.Completion completion) {
            ui.post(() -> {
                if (isFinishing() || isDestroyed() || !resumed) {
                    WriteSessionHost.shared().deferCompletion(completion);
                    return;
                }
                handleWriteCompletion(completion);
            });
        }
    };

    private boolean isSessionActive() {
        return session != null || WriteSessionHost.shared().isRunning();
    }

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
        actions.add(button("Read snapshot", false, v -> startOrCancel(Mode.SNAPSHOT, null)));
        actions.add(button("Start live", false, v -> startOrCancel(Mode.LIVE, null)));
        actions.add(button("Read stored codes", false, v -> startOrCancel(Mode.CODES, null)));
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

        inspectionBanner = new TextView(this);
        inspectionBanner.setTextSize(14);
        inspectionBanner.setTypeface(Typeface.DEFAULT_BOLD);
        inspectionBanner.setPadding(dp(14), dp(12), dp(14), dp(12));
        inspectionBanner.setVisibility(View.GONE);
        add(inspectionBanner, 8);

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
                v -> requestWrite(EtacsCatalog.Bank.CUSTOM, editor.stagedCustom, false, null));
        stagedBox.addView(writeCustomBtn, btnLp);
        writeVariantBtn = makeButton("Write Variant changes to car (reboots ETACS)", RUST, Color.WHITE,
                v -> requestWrite(EtacsCatalog.Bank.VARIANT, editor.stagedVariant, false, null));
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

        report = label("", 14, 0xffb3f6e5, false, 8);
        report.setTypeface(Typeface.MONOSPACE);
        report.setPadding(dp(16), dp(16), dp(16), dp(16));
        report.setBackground(panel(NAVY));
        report.setTextIsSelectable(true);

        saveKon = button("Save Variant backup (.kon)", false,
                v -> exportCodingBackup(true, editor.liveSessionCapture && !editor.exportedKon));
        saveCuf = button("Save Custom backup (.cuf)", false,
                v -> exportCodingBackup(false, editor.liveSessionCapture && !editor.exportedCuf));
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
            Etacs.Capture restored = restoreCapture(saved);
            boolean restoredLive = saved.getBoolean("liveCap", false);
            editor.loadCapture(restored, restoredLive, true);
            editor.exportedKon = saved.getBoolean("expKon", false);
            editor.exportedCuf = saved.getBoolean("expCuf", false);
            pendingExportOriginal = saved.getBoolean("pendExpOrig", false);
            pendingExportReq = saved.getInt("pendExpReq", 0);
            filterBox.setText(saved.getString("filter", ""));
            modifiedOnlyBox.setChecked(saved.getBoolean("modOnly", false));
            if (editor.canEditOffline()) {
                String sc = saved.getString("stagedCus", "");
                String sv = saved.getString("stagedVar", "");
                if (!sc.isEmpty() && editor.activeCapture.hasCustom()) {
                    byte[] parsed = EtacsCatalog.parseHex(sc);
                    if (parsed.length == editor.activeCapture.customData.length) editor.stagedCustom = parsed;
                }
                if (!sv.isEmpty() && editor.activeCapture.hasVariant()) {
                    byte[] parsed = EtacsCatalog.parseHex(sv);
                    if (parsed.length == editor.activeCapture.variantData.length) editor.stagedVariant = parsed;
                }
            }
            status.setText(saved.getString("status", ""));
        }
        renderReportView();
    }

    private void loadCaptureIntoEditor(Etacs.Capture cap, boolean isLive, boolean resetBackupFlags) {
        editor.loadCapture(cap, isLive, resetBackupFlags);
    }

    private void resetStagedChanges() {
        if (editor.activeCapture == null) return;
        editor.resetStaged();
        modifiedOnlyBox.setChecked(false);
        renderReportView();
        Toast.makeText(this, "Staged changes reset to baseline.", Toast.LENGTH_SHORT).show();
    }

    private boolean hasCustomEdits() { return editor.hasCustomEdits(); }

    private boolean hasVariantEdits() { return editor.hasVariantEdits(); }

    private void renderReportView() {
        Etacs.Capture cap = editor.activeCapture;
        boolean hasCapture = editor.hasCoding();
        boolean idle = !isSessionActive();
        boolean showTabs = idle && hasCapture;
        tabRow.setVisibility(showTabs ? View.VISIBLE : View.GONE);

        // Inspection / safety banner for damaged, unknown-part, or offline files (#20, #21)
        if (showTabs && !cap.integrityValid) {
            inspectionBanner.setBackground(borderedPanel(RUST_BG, RUST));
            inspectionBanner.setTextColor(RUST);
            inspectionBanner.setText("Damaged coding file (CRC or copy check failed) · inspection only. Editing, exporting, and writing are disabled.");
            inspectionBanner.setVisibility(View.VISIBLE);
        } else if (showTabs && !cap.hasKnownSupportedPart()) {
            inspectionBanner.setBackground(borderedPanel(AMBER_BG, AMBER_TEXT));
            inspectionBanner.setTextColor(AMBER_TEXT);
            inspectionBanner.setText("ETACS part number is missing or unsupported · inspection only. Direct writing is disabled.");
            inspectionBanner.setVisibility(View.VISIBLE);
        } else if (showTabs && !editor.liveSessionCapture) {
            inspectionBanner.setBackground(borderedPanel(MINT, TEAL));
            inspectionBanner.setTextColor(TEAL);
            inspectionBanner.setText("Offline file · You can inspect, edit, and export .kon/.cuf backups here. To write to a vehicle, run Read ETACS live or use Restore backup.");
            inspectionBanner.setVisibility(View.VISIBLE);
        } else {
            inspectionBanner.setVisibility(View.GONE);
        }

        if (showTabs) {
            int customCount = cap.hasCustom() ? EtacsCatalog.decode(EtacsCatalog.Bank.CUSTOM, editor.stagedCustom).size() : 0;
            int variantCount = cap.hasVariant() ? EtacsCatalog.decode(EtacsCatalog.Bank.VARIANT, editor.stagedVariant).size() : 0;
            int customMod = hasCustomEdits() ? EtacsCatalog.countChangedFields(EtacsCatalog.Bank.CUSTOM, cap.customData, editor.stagedCustom) : 0;
            int variantMod = hasVariantEdits() ? EtacsCatalog.countChangedFields(EtacsCatalog.Bank.VARIANT, cap.variantData, editor.stagedVariant) : 0;
            tabCustom.setVisibility(cap.hasCustom() ? View.VISIBLE : View.GONE);
            tabVariant.setVisibility(cap.hasVariant() ? View.VISIBLE : View.GONE);
            tabCustom.setText(customMod > 0 ? "Custom (" + customMod + "*)" : "Custom (" + customCount + ")");
            tabVariant.setText(variantMod > 0 ? "Variant (" + variantMod + "*)" : "Variant (" + variantCount + ")");
            if (activeTab == TAB_CUSTOM && !cap.hasCustom()) activeTab = TAB_SUMMARY;
            if (activeTab == TAB_VARIANT && !cap.hasVariant()) activeTab = TAB_SUMMARY;
            styleTab(tabSummary, activeTab == TAB_SUMMARY);
            styleTab(tabCustom, activeTab == TAB_CUSTOM);
            styleTab(tabVariant, activeTab == TAB_VARIANT);
        } else {
            activeTab = TAB_SUMMARY;
        }

        // Staged banner
        boolean cusEdits = idle && editor.canEditOffline() && hasCustomEdits();
        boolean varEdits = idle && editor.canEditOffline() && hasVariantEdits();
        stagedBox.setVisibility((cusEdits || varEdits) ? View.VISIBLE : View.GONE);
        if (cusEdits || varEdits) {
            int cMod = cusEdits ? EtacsCatalog.countChangedFields(EtacsCatalog.Bank.CUSTOM, cap.customData, editor.stagedCustom) : 0;
            int vMod = varEdits ? EtacsCatalog.countChangedFields(EtacsCatalog.Bank.VARIANT, cap.variantData, editor.stagedVariant) : 0;
            StringBuilder sb = new StringBuilder("Staged changes · ");
            if (cMod > 0) sb.append(cMod).append(" Custom");
            if (cMod > 0 && vMod > 0) sb.append(", ");
            if (vMod > 0) sb.append(vMod).append(" Variant");
            if (editor.liveSessionCapture) {
                sb.append("\nBackups: ");
                if (cap.hasVariant()) sb.append(".kon ").append(editor.exportedKon ? "saved" : "REQUIRED");
                if (cap.hasVariant() && cap.hasCustom()) sb.append(" · ");
                if (cap.hasCustom()) sb.append(".cuf ").append(editor.exportedCuf ? "saved" : "REQUIRED");
            } else {
                sb.append("\nOffline edits · export as .kon / .cuf to use with Restore backup (direct write requires a live ETACS read).");
            }
            stagedLabel.setText(sb.toString());
            writeCustomBtn.setVisibility(cusEdits && editor.canDirectWrite(EtacsCatalog.Bank.CUSTOM) ? View.VISIBLE : View.GONE);
            writeVariantBtn.setVisibility(varEdits && editor.canDirectWrite(EtacsCatalog.Bank.VARIANT) ? View.VISIBLE : View.GONE);
        }

        boolean showEditor = showTabs && activeTab != TAB_SUMMARY;
        filterBox.setVisibility(showEditor ? View.VISIBLE : View.GONE);
        modifiedOnlyBox.setVisibility(showEditor ? View.VISIBLE : View.GONE);
        editorList.setVisibility(showEditor ? View.VISIBLE : View.GONE);

        if (showEditor) {
            report.setVisibility(View.GONE);
            renderEditorList();
        } else {
            editorList.removeAllViews();
            report.setText(summaryText);
            report.setVisibility(summaryText.isEmpty() ? View.GONE : View.VISIBLE);
        }

        boolean idleWithReport = idle && !summaryText.isEmpty();
        save.setVisibility(idleWithReport ? View.VISIBLE : View.GONE);
        copy.setVisibility(idleWithReport ? View.VISIBLE : View.GONE);
        boolean canExport = idle && editor.canExportCoding();
        saveKon.setVisibility(canExport && cap.hasVariant() ? View.VISIBLE : View.GONE);
        saveCuf.setVisibility(canExport && cap.hasCustom() ? View.VISIBLE : View.GONE);
        if (canExport && cap.hasVariant()) {
            saveKon.setText(editor.liveSessionCapture && !editor.exportedKon
                    ? "Save original Variant backup (.kon)"
                    : (hasVariantEdits() ? "Export edited Variant (.kon)"
                    : (editor.exportedKon ? "Save Variant backup (.kon) ✓" : "Save Variant backup (.kon)")));
        }
        if (canExport && cap.hasCustom()) {
            saveCuf.setText(editor.liveSessionCapture && !editor.exportedCuf
                    ? "Save original Custom backup (.cuf)"
                    : (hasCustomEdits() ? "Export edited Custom (.cuf)"
                    : (editor.exportedCuf ? "Save Custom backup (.cuf) ✓" : "Save Custom backup (.cuf)")));
        }
        boolean canCompare = idleWithReport && (CustomComparison.supported(summaryText) || hasCapture);
        compare.setVisibility(canCompare ? View.VISIBLE : View.GONE);
    }

    private void renderEditorList() {
        editorList.removeAllViews();
        Etacs.Capture cap = editor.activeCapture;
        if (cap == null) return;
        EtacsCatalog.Bank bank = activeTab == TAB_CUSTOM ? EtacsCatalog.Bank.CUSTOM : EtacsCatalog.Bank.VARIANT;
        byte[] base = bank == EtacsCatalog.Bank.CUSTOM ? cap.customData : cap.variantData;
        byte[] current = bank == EtacsCatalog.Bank.CUSTOM ? editor.stagedCustom : editor.stagedVariant;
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

        card.setOnClickListener(v -> {
            if (!editor.canEditOffline()) {
                Toast.makeText(this, "Damaged coding file is inspection-only and cannot be edited.", Toast.LENGTH_LONG).show();
                return;
            }
            showFieldPicker(field, origCode, curCode);
        });
        return card;
    }

    private void showFieldPicker(EtacsCatalog.Field field, int origCode, int curCode) {
        if (!editor.canEditOffline()) return;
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
                    byte[] target = field.bank == EtacsCatalog.Bank.CUSTOM ? editor.stagedCustom : editor.stagedVariant;
                    field.writeCode(target, chosen);
                    dialog.dismiss();
                    renderReportView();
                })
                .setNegativeButton("Cancel", null);
        if (origCode != curCode) {
            dlg.setNeutralButton("Revert to original", (dialog, which) -> {
                byte[] target = field.bank == EtacsCatalog.Bank.CUSTOM ? editor.stagedCustom : editor.stagedVariant;
                field.writeCode(target, origCode);
                renderReportView();
            });
        }
        dlg.show();
    }

    private void requestWrite(EtacsCatalog.Bank bank, byte[] targetBytes, boolean isRestore, String restorePart) {
        if (isSessionActive()) {
            status.setText("Wait for the active session to finish before starting another write.");
            scroll.scrollTo(0, 0);
            return;
        }
        if (picker.getSelectedItemPosition() <= 0) {
            status.setText("Choose your OBD adapter first before writing.");
            scroll.scrollTo(0, 0);
            return;
        }
        boolean isVariant = bank == EtacsCatalog.Bank.VARIANT;

        if (!isRestore) {
            // Block damaged, unknown-part, or offline-loaded files from direct staged writes (#20, #21).
            if (!editor.canDirectWrite(bank)) {
                String reason = editor.isDamagedCapture()
                        ? "Damaged coding files are inspection-only and cannot be written to ETACS."
                        : (editor.activeCapture != null && !editor.activeCapture.hasKnownSupportedPart()
                        ? "Cannot write without a verified, supported ETACS part number."
                        : "Direct staged writes require a live ETACS read baseline. Read ETACS live or export and use Restore backup.");
                status.setText(reason);
                Toast.makeText(this, reason, Toast.LENGTH_LONG).show();
                return;
            }
            // Mandatory backup gate for live edits (restoring a verified backup file is already backed up)
            if (!isVariant && !editor.exportedCuf) {
                new AlertDialog.Builder(this)
                        .setTitle("Backup required first")
                        .setMessage("Save your original Custom backup (.cuf) before writing Custom changes to ETACS.")
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton("Save Custom (.cuf) now", (d, w) -> exportCodingBackup(false, true))
                        .show();
                return;
            }
            if (isVariant && (!editor.exportedKon || !editor.exportedCuf)) {
                String missing = !editor.exportedKon && !editor.exportedCuf ? "both Variant (.kon) and Custom (.cuf) backups"
                        : (!editor.exportedKon ? "your Variant (.kon) backup" : "your Custom (.cuf) backup");
                boolean saveKonFirst = !editor.exportedKon;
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
                ? (restorePart == null ? "" : restorePart.trim().toUpperCase(Locale.ROOT))
                : (editor.activeCapture != null ? editor.activeCapture.part : "");
        if (part.isEmpty() || !EtacsCatalog.supportsPart(part)) {
            String msg = "Missing or unsupported ETACS part number. Write blocked for safety.";
            status.setText(msg);
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
            return;
        }

        Etacs.Capture cap = editor.activeCapture;
        byte[] expectedBaseline = isRestore ? null
                : (isVariant ? cap.variantData : cap.customData);

        StringBuilder msg = new StringBuilder();
        msg.append("Park with parking brake ON, ignition ON, engine OFF (0 RPM / 0 km/h), and battery 11.5–15.5 V.\n\n");
        msg.append("Target ETACS: ").append(part).append('\n');
        msg.append("Bank: ").append(isVariant ? "Variant (3B B0)" : "Custom (3B B2)")
           .append(" · ").append(targetBytes.length).append(" bytes (CRC ")
           .append(CodingFile.crc16(EtacsCatalog.toHex(targetBytes))).append(")\n\n");

        if (isRestore) {
            msg.append("Action: Restore full ").append(isVariant ? "Variant (.kon)" : "Custom (.cuf)").append(" backup to ETACS.\n");
            boolean samePart = cap != null && editor.liveSessionCapture
                    && cap.hasKnownSupportedPart() && part.equalsIgnoreCase(cap.part);
            if (samePart && ((isVariant && cap.hasVariant()) || (!isVariant && cap.hasCustom()))) {
                byte[] base = isVariant ? cap.variantData : cap.customData;
                msg.append('\n').append(EtacsCatalog.formatDiff(bank, base, targetBytes)).append('\n');
            }
        } else if (cap != null) {
            msg.append(EtacsCatalog.formatDiff(bank, expectedBaseline, targetBytes)).append('\n');
            List<String> warns = EtacsCatalog.collectModifiedWarnings(bank, expectedBaseline, targetBytes);
            if (!warns.isEmpty()) {
                msg.append("\nGEN2 advisories:\n");
                for (String w : warns) msg.append("• ").append(w).append('\n');
            }
        }

        if (isVariant) {
            msg.append("\nWARNING: Variant write backs up live Variant & Custom from the connected ECU, pauses DTC storage, unlocks SecurityAccess, preserves the live 4-byte trailer, writes Variant, and reboots ETACS (11 01). Custom coding inside ETACS may be reset — keep your .cuf backup ready to restore afterward.");
        } else {
            msg.append("\nCustom write backs up live Custom from the connected ECU, sends 3B B2, and immediately verifies by reading 21 B2 back. No ETACS reboot is required.");
        }

        new AlertDialog.Builder(this)
                .setTitle(isRestore
                        ? (isVariant ? "Confirm Variant restore" : "Confirm Custom restore")
                        : (isVariant ? "Confirm Variant write" : "Confirm Custom write"))
                .setMessage(msg.toString())
                .setNegativeButton("Cancel", null)
                .setPositiveButton(isVariant ? "Write Variant" : "Write Custom", (d, w) -> {
                    startOrCancel(isVariant ? Mode.WRITE_VARIANT : Mode.WRITE_CUSTOM,
                            new VehicleCheck.WriteRequest(part, targetBytes, expectedBaseline, isRestore));
                })
                .show();
    }

    /**
     * Saves only the live bank bytes read directly from the connected ECU (#15).
     * Variant writes call this separately for both live Variant (.kon) and live Custom (.cuf).
     * Returns null on storage failure so Etacs aborts the write before touching the ECU (#16).
     */
    private static String savePreWriteAutoBackup(Context appCtx, String vin, String part,
                                                 EtacsCatalog.Bank bank, byte[] liveData) {
        if (liveData == null || liveData.length == 0) return null;
        String stamp = new java.text.SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date());
        String partTag = (part == null || part.isEmpty()) ? "ETACS" : part.trim().toUpperCase(Locale.ROOT);
        String ext = bank == EtacsCatalog.Bank.VARIANT ? ".kon" : ".cuf";
        String fileName = "auto-" + partTag + "-" + stamp + ext;
        return saveAutoBackupFile(appCtx, fileName, CodingFile.encode(vin, partTag, liveData));
    }

    private static String saveAutoBackupFile(Context appCtx, String fileName, byte[] data) {
        if (Build.VERSION.SDK_INT >= 29) {
            ContentResolver cr = appCtx.getContentResolver();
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
                    int updated = cr.update(uri, done, null, null);
                    if (updated > 0) {
                        return "Downloads/DiamondController/" + fileName;
                    }
                    try { cr.delete(uri, null, null); } catch (RuntimeException ignored) {}
                }
            } catch (IOException | RuntimeException e) {
                if (uri != null) {
                    try { cr.delete(uri, null, null); } catch (RuntimeException ignored) {}
                }
            }
        }
        try {
            File extDir = appCtx.getExternalFilesDir("backups");
            if (extDir != null && (extDir.exists() || extDir.mkdirs())) {
                writeBytes(new File(extDir, fileName), data);
                return "Android/data/" + appCtx.getPackageName() + "/files/backups/" + fileName;
            }
        } catch (IOException | RuntimeException ignored) {}
        try {
            File dir = new File(appCtx.getFilesDir(), "backups");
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
                b.getString("cap_src", ""),
                b.getBoolean("cap_integrity", true),
                b.getBoolean("cap_live", false));
    }

    @Override protected void onSaveInstanceState(Bundle b) {
        boolean writeRunning = WriteSessionHost.shared().isRunning();
        b.putString("started", started);
        b.putString("reportStatus", writeRunning ? "ETACS write running in background…"
                : (session == null ? reportStatus : interruption()));
        b.putString("summaryText", summaryText);
        b.putInt("activeTab", activeTab);
        b.putBoolean("liveCap", editor.liveSessionCapture);
        b.putBoolean("expKon", editor.exportedKon);
        b.putBoolean("expCuf", editor.exportedCuf);
        b.putBoolean("pendExpOrig", pendingExportOriginal);
        b.putInt("pendExpReq", pendingExportReq);
        b.putString("filter", filterBox.getText().toString());
        b.putBoolean("modOnly", modifiedOnlyBox.isChecked());
        b.putString("status", writeRunning ? "ETACS write running in background…"
                : (session == null ? status.getText().toString() : interruption()));
        Etacs.Capture cap = editor.activeCapture;
        if (cap != null && cap.hasCoding()) {
            b.putString("cap_part", cap.part);
            b.putString("cap_sw", cap.software);
            b.putInt("cap_diag", cap.diagVersion);
            b.putString("cap_vin", cap.vin);
            b.putString("cap_var", EtacsCatalog.toHex(cap.variantData));
            b.putString("cap_tr", EtacsCatalog.toHex(cap.variantTrailer));
            b.putString("cap_cus", EtacsCatalog.toHex(cap.customData));
            b.putString("cap_src", cap.sourceLabel);
            b.putBoolean("cap_integrity", cap.integrityValid);
            b.putBoolean("cap_live", cap.fromLive);
            b.putString("stagedCus", EtacsCatalog.toHex(editor.stagedCustom));
            b.putString("stagedVar", EtacsCatalog.toHex(editor.stagedVariant));
        }
        super.onSaveInstanceState(b);
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        WriteSessionHost.Snapshot snap = WriteSessionHost.shared().attach(writeListener);
        if (snap != null) {
            if (snap.running) {
                started = snap.started;
                summaryText = snap.summaryText;
                enterBusyUi(snap.mode, snap.statusText);
                return;
            }
            if (snap.pendingCompletion != null) {
                handleWriteCompletion(snap.pendingCompletion);
                return;
            }
        }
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
            if (summaryText.isEmpty() && !isSessionActive()) status.setText("Select only your OBD adapter.");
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
        Etacs.Capture cap = editor.activeCapture;
        StringBuilder sb = new StringBuilder();
        sb.append("Diamond Controller ").append(VERSION)
          .append("\nStarted ").append(started)
          .append("\n").append(reportStatus)
          .append("\n").append(summaryText);
        if (cap != null && cap.hasCustom()) {
            boolean edited = hasCustomEdits();
            sb.append(edited ? "\n\n=== Decoded Custom (STAGED EDITS — not yet written) ===\n"
                             : "\n\n=== Decoded Custom ===\n");
            if (edited) {
                sb.append(EtacsCatalog.formatDiff(EtacsCatalog.Bank.CUSTOM, cap.customData, editor.stagedCustom))
                  .append("\n\n");
            }
            sb.append(EtacsCatalog.formatDecoded(EtacsCatalog.Bank.CUSTOM, editor.stagedCustom, ""));
        }
        if (cap != null && cap.hasVariant()) {
            boolean edited = hasVariantEdits();
            sb.append(edited ? "\n\n=== Decoded Variant (STAGED EDITS — not yet written) ===\n"
                             : "\n\n=== Decoded Variant ===\n");
            if (edited) {
                sb.append(EtacsCatalog.formatDiff(EtacsCatalog.Bank.VARIANT, cap.variantData, editor.stagedVariant))
                  .append("\n\n");
            }
            sb.append(EtacsCatalog.formatDecoded(EtacsCatalog.Bank.VARIANT, editor.stagedVariant, ""));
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
        Etacs.Capture cap = editor.activeCapture;
        if (cap == null || !editor.canExportCoding()) return;
        boolean edited = variant ? hasVariantEdits() : hasCustomEdits();
        boolean isOriginal = forceOriginal || !edited;
        byte[] data = variant
                ? (isOriginal ? cap.variantData : editor.stagedVariant)
                : (isOriginal ? cap.customData : editor.stagedCustom);
        if (data.length == 0) return;
        pendingBytes = CodingFile.encode(cap.vin, cap.part, data);
        pendingExportOriginal = isOriginal;
        pendingExportReq = variant ? REQ_SAVE_KON : REQ_SAVE_CUF;
        String date = new java.text.SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date());
        String partTag = cap.part.isEmpty() ? "ETACS" : cap.part;
        String suffix = isOriginal ? "" : "-edited";
        String ext = variant ? ".kon" : ".cuf";
        createDocument(pendingExportReq, "application/octet-stream",
                "ETACS-" + partTag + "-" + date + suffix + ext);
    }

    private void exportUnappliedCustomEdits(String vin, String part, byte[] customBytes) {
        if (customBytes == null || customBytes.length == 0) return;
        String partTag = (part == null || part.isEmpty()) ? "ETACS" : part;
        pendingBytes = CodingFile.encode(vin == null ? "" : vin, partTag, customBytes);
        pendingExportOriginal = false;
        pendingExportReq = REQ_SAVE_CUF;
        String date = new java.text.SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date());
        createDocument(REQ_SAVE_CUF, "application/octet-stream",
                "ETACS-" + partTag + "-" + date + "-staged.cuf");
    }

    private byte[] rebuildExportBytes(int request, boolean wasOriginal) {
        if (request == REQ_SAVE_REPORT) {
            return summaryText.isEmpty() ? null : fullReportText().getBytes(StandardCharsets.UTF_8);
        }
        Etacs.Capture cap = editor.activeCapture;
        if (cap == null || !editor.canExportCoding()) return null;
        if (request == REQ_SAVE_KON && cap.hasVariant()) {
            byte[] data = wasOriginal ? cap.variantData : editor.stagedVariant;
            return data.length == 0 ? null : CodingFile.encode(cap.vin, cap.part, data);
        }
        if (request == REQ_SAVE_CUF && cap.hasCustom()) {
            byte[] data = wasOriginal ? cap.customData : editor.stagedCustom;
            return data.length == 0 ? null : CodingFile.encode(cap.vin, cap.part, data);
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
        Etacs.Capture currentCap = editor.activeCapture;
        new Thread(() -> {
            try {
                if (request == REQ_SAVE_REPORT || request == REQ_SAVE_KON || request == REQ_SAVE_CUF) {
                    try (OutputStream out = getContentResolver().openOutputStream(uri, "wt")) {
                        if (out == null) throw new IOException();
                        out.write(bytesToWrite);
                    }
                    ui.post(() -> {
                        if (request == REQ_SAVE_KON && originalSaved) editor.exportedKon = true;
                        if (request == REQ_SAVE_CUF && originalSaved) editor.exportedCuf = true;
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
                        if (isSessionActive()) return;
                        started = VehicleCheck.timestamp();
                        reportStatus = loaded.integrityValid ? "Loaded offline file." : "Loaded damaged file (inspection only).";
                        loadCaptureIntoEditor(loaded, false, true);
                        summaryText = text;
                        activeTab = loaded.hasCustom() ? TAB_CUSTOM : TAB_VARIANT;
                        filterBox.setText("");
                        modifiedOnlyBox.setChecked(false);
                        status.setText("Loaded " + (name == null ? "file" : name)
                                + (loaded.integrityValid ? " offline." : " (damaged — inspection only)."));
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
                    if (!EditorState.canRestoreRecord(rec)) {
                        String why = rec.part.isEmpty()
                                ? "Backup file is missing an ETACS part number. Restore blocked for safety."
                                : "Backup part " + rec.part + " is outside the supported 8637A640–8637A647 catalog.";
                        notifyUser(why);
                        return;
                    }
                    String lower = name == null ? "" : name.toLowerCase(Locale.ROOT);
                    boolean isVariant = lower.endsWith(".kon")
                            || (!lower.endsWith(".cuf") && rec.coding.length >= EtacsCatalog.MIN_VARIANT_BYTES);
                    EtacsCatalog.Bank bank = isVariant ? EtacsCatalog.Bank.VARIANT : EtacsCatalog.Bank.CUSTOM;
                    ui.post(() -> {
                        if (isSessionActive()) return;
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
                        if (!isSessionActive() && currentSummary.equals(summaryText)) {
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
        if (isSessionActive()) {
            status.setText("Wait for the active session to finish first.");
            return;
        }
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

    private void confirmClearEtacsDtcs() {
        if (isSessionActive()) {
            status.setText("Wait for the active session to finish first.");
            return;
        }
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

    private void enterBusyUi(Mode mode, String statusText) {
        activeTab = TAB_SUMMARY;
        renderReportView();
        scroll.setKeepScreenOn(true);
        vehicleActions(false);
        inspectFile.setVisibility(View.GONE);
        settings.setVisibility(View.GONE);
        picker.setVisibility(View.GONE);
        action.setEnabled(true);
        action.setText(mode == Mode.LIVE ? "Stop live"
                : ((mode == Mode.WRITE_CUSTOM || mode == Mode.WRITE_VARIANT) ? "Force cancel write" : "Cancel"));
        scroll.scrollTo(0, 0);
        status.setText(statusText);
    }

    private void exitBusyUi() {
        scroll.setKeepScreenOn(false);
        action.setText("Check adapter only");
        inspectFile.setVisibility(View.VISIBLE);
        settings.setVisibility(View.VISIBLE);
        if (!devices.isEmpty()) {
            picker.setVisibility(View.VISIBLE);
            vehicleActions(true);
        } else {
            refresh();
        }
    }

    private void startOrCancel(Mode mode, VehicleCheck.WriteRequest writeReq) {
        if (WriteSessionHost.shared().isRunning()) {
            Mode runningMode = WriteSessionHost.shared().activeMode();
            if (runningMode == Mode.WRITE_CUSTOM || runningMode == Mode.WRITE_VARIANT) {
                new AlertDialog.Builder(this)
                        .setTitle("ETACS write in progress")
                        .setMessage("Interrupting an active ETACS write can cut off CAN frames mid-transfer or leave DTC storage paused until the next ignition cycle.\n\nOnly force-cancel if the adapter is unresponsive.")
                        .setNegativeButton("Keep waiting", null)
                        .setPositiveButton("Force cancel", (d, w) ->
                                WriteSessionHost.shared().forceCancel("Write force-cancelled by user. Re-read ETACS to verify state."))
                        .show();
                return;
            }
            WriteSessionHost.shared().forceCancel("ETACS operation cancelled by user.");
            return;
        }
        if (session != null) {
            final Session running = session;
            running.stop(running.mode == Mode.LIVE ? "Live stopped." : "Check cancelled.", null, null);
            return;
        }
        if (permissionNeeded) { requestPermissions(new String[]{PERMISSION}, 1); return; }
        int index = picker.getSelectedItemPosition() - 1;
        if (index < 0 || index >= devices.size()) { status.setText("Choose your OBD adapter first."); return; }

        started = VehicleCheck.timestamp();
        reportStatus = "";
        summaryText = "";
        BluetoothDevice device = devices.get(index);
        long timeoutMs = mode == Mode.ADAPTER ? 20000L
                : (mode == Mode.WRITE_VARIANT ? 90000L : (mode == Mode.ETACS_FULL || mode == Mode.WRITE_CUSTOM ? 60000L : 35000L));

        if (VehicleCheck.isWriteMode(mode)) {
            final Context appCtx = getApplicationContext();
            boolean launched = WriteSessionHost.shared().start(
                    mode,
                    started,
                    new BluetoothWriteTransport(device),
                    writeReq,
                    null,
                    (vin, part, bank, liveData) -> savePreWriteAutoBackup(appCtx, vin, part, bank, liveData),
                    timeoutMs,
                    writeListener);
            if (!launched) {
                status.setText("Another ETACS write is already running.");
                return;
            }
            enterBusyUi(mode, "Connecting for ETACS write…");
            return;
        }

        loadCaptureIntoEditor(null, false, true);
        filterBox.setText("");
        modifiedOnlyBox.setChecked(false);
        session = new Session(device, mode);
        enterBusyUi(mode, "Connecting over serial Bluetooth…");
        ui.postDelayed(session.timeout, timeoutMs);
        new Thread(session, "adapter-check").start();
    }

    private void handleWriteCompletion(WriteSessionHost.Completion c) {
        exitBusyUi();
        started = c.started;
        summaryText = c.summaryText;
        reportStatus = c.message;

        EditorState.ApplyResult applied = editor.applySessionResult(
                c.mode, c.capture, c.outcome, c.transportConnected);

        renderReportView();
        String finalStatus = applied.invalidatedBaseline
                ? c.message + " Tap Read ETACS Variant + Custom before making further edits."
                : c.message;
        status.setText(finalStatus);

        if (applied.preservedOtherBankEdits) {
            Toast.makeText(this, "Staged edits in the other coding bank were preserved.", Toast.LENGTH_LONG).show();
        } else if (applied.droppedUnrelatedVariant) {
            Toast.makeText(this, "Previous unrelated Variant data was cleared.", Toast.LENGTH_LONG).show();
        }

        Etacs.WriteOutcome outcome = c.outcome;
        boolean confirmedReboot = outcome != null && outcome.ok && outcome.rebooted && outcome.verified;

        if (applied.hasUnappliedCustomEdits()) {
            String diff = EtacsCatalog.formatDiff(
                    EtacsCatalog.Bank.CUSTOM, applied.unappliedCustomBaseline, applied.unappliedCustomStaged);
            String capPart = editor.activeCapture != null ? editor.activeCapture.part : "";
            String capVin = editor.activeCapture != null ? editor.activeCapture.vin : "";
            AlertDialog.Builder dlg = new AlertDialog.Builder(this)
                    .setTitle("Pending Custom edits need attention")
                    .setMessage("Your Variant write changed or reset Custom coding inside ETACS, so your previously staged Custom edits were NOT silently discarded:\n\n"
                            + diff + "\n\nExport them as a .cuf file or restore your original .cuf backup.")
                    .setNegativeButton("Dismiss", null)
                    .setPositiveButton("Export staged Custom (.cuf)", (d, w) ->
                            exportUnappliedCustomEdits(capVin, capPart, applied.unappliedCustomStaged));
            if (confirmedReboot) {
                dlg.setNeutralButton("Restore backup (.cuf)", (d, w) -> openDocument(REQ_RESTORE_FILE));
            }
            dlg.show();
        } else if (confirmedReboot) {
            new AlertDialog.Builder(this)
                    .setTitle("Variant written & ETACS rebooted")
                    .setMessage("Variant coding was written, verified, and ETACS rebooted. Mitsubishi ETACS typically resets Custom coding after a Variant write.\n\nWould you like to restore your saved Custom (.cuf) backup now?")
                    .setNegativeButton("Later", null)
                    .setPositiveButton("Restore Custom (.cuf)", (d, w) -> openDocument(REQ_RESTORE_FILE))
                    .show();
        } else if (outcome != null && !outcome.ok && (outcome.uncertain || outcome.wrote)) {
            new AlertDialog.Builder(this)
                    .setTitle("ETACS write requires attention")
                    .setMessage(finalStatus)
                    .setPositiveButton("OK", null)
                    .show();
        }
    }

    private String interruption() {
        return session != null && session.mode == Mode.LIVE
                ? "Live stopped when the screen closed. Last complete reading shown. Start live to reconnect."
                : "Check interrupted. Please retry.";
    }

    @Override protected void onStop() {
        resumed = false;
        if (session != null) session.stop(interruption(), null, null);
        // Detach UI from any active write WITHOUT cancelling or closing the Bluetooth socket (#24).
        WriteSessionHost.shared().detach(writeListener);
        super.onStop();
    }

    private static final class BluetoothWriteTransport implements WriteSessionHost.Transport {
        private final BluetoothDevice device;
        private volatile BluetoothSocket socket;

        BluetoothWriteTransport(BluetoothDevice device) {
            this.device = device;
        }

        @Override public void connect() throws IOException {
            BluetoothSocket s = device.createRfcommSocketToServiceRecord(SPP);
            socket = s;
            s.connect();
        }

        @Override public InputStream input() throws IOException {
            BluetoothSocket s = socket;
            if (s == null) throw new IOException("Socket closed");
            return s.getInputStream();
        }

        @Override public OutputStream output() throws IOException {
            BluetoothSocket s = socket;
            if (s == null) throw new IOException("Socket closed");
            return s.getOutputStream();
        }

        @Override public void settle(InputStream in) throws IOException, InterruptedException {
            Probe.settle(in);
        }

        @Override public void close() {
            BluetoothSocket s = socket;
            if (s != null) {
                try { s.close(); } catch (IOException ignored) {}
            }
        }
    }

    private final class Session implements Runnable {
        final BluetoothDevice device;
        final Mode mode;
        volatile BluetoothSocket socket;
        volatile boolean cancelled;
        final Runnable timeout = () -> stop(Probe.Outcome.TIMEOUT.title + ". " + Probe.Outcome.TIMEOUT.advice, null, null);

        Session(BluetoothDevice device, Mode mode) {
            this.device = device;
            this.mode = mode;
        }

        void close() {
            BluetoothSocket s = socket;
            if (s != null) try { s.close(); } catch (IOException ignored) {}
        }

        void stop(String message, Etacs.Capture cap, Etacs.WriteOutcome outcome) {
            if (session != this) return;
            session = null;
            cancelled = true;
            ui.removeCallbacks(timeout);
            new Thread(this::close).start();
            exitBusyUi();
            reportStatus = message;

            editor.applySessionResult(mode, cap, outcome, false);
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
            ui.post(() -> stop(message, finalCap, null));
        }
    }
}
