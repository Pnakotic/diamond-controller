package app.asx.adaptercheck;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.database.Cursor;
import android.graphics.*;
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
    static final String VERSION = InspectionReport.APP_VERSION;
    private static final UUID SPP = UUID.fromString("00001101-0000-1000-8000-00805f9b34fb");
    private static final String PREFS = "diamond_prefs";
    private static final String PREF_THEME = "theme_mode";
    private static final String PREF_LAST_ADAPTER = "last_adapter";
    private static final String PREF_LAST_PROFILE_PREFIX = "last_profile_";
    private static final String PREF_CUSTOM_PIDS = "custom_live_pids";
    private static final String PREF_NICK_PREFIX = "vehicle_nick_";
    private static final String PREF_TRIP_ROAD_MAP = "trip_road_map_opt_in";
    private static final String PERMISSION = Manifest.permission.BLUETOOTH_CONNECT;
    private static final int REQ_SAVE_REPORT = 2;
    private static final int REQ_COMPARE_FILE = 3;
    private static final int REQ_SAVE_KON = 4;
    private static final int REQ_SAVE_CUF = 5;
    private static final int REQ_LOAD_FILE = 6;
    private static final int REQ_RESTORE_FILE = 7;
    private static final int REQ_SAVE_CSV = 8;
    private static final int REQ_SAVE_STAGED_CUF = 9;
    private static final int REQ_SAVE_HTML = 10;
    private static final int REQ_SAVE_PDF = 11;
    private static final int REQ_SAVE_MD = 12;
    private static final int REQ_SAVE_GPX = 13;
    private static final int REQ_SAVE_ENHANCED_TXT = 14;
    private static final int REQ_SAVE_VAULT_ZIP = 15;
    private static final int REQ_IMPORT_VAULT_ZIP = 16;
    private static final int REQ_SAVE_TRENDS_MD = 17;
    private static final int REQ_SAVE_TRIP_BUNDLE_ZIP = 18;
    private static final int REQ_TRIP_PERMS = 102;
    private static final int TAB_SUMMARY = 0, TAB_CUSTOM = 1, TAB_VARIANT = 2;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final List<BluetoothDevice> devices = new ArrayList<>();
    private final EditorState editor = new EditorState();
    private SharedPreferences prefs;
    private int themeMode = UiTheme.MODE_AUTO;
    private UiTheme theme = UiTheme.LIGHT;

    private LinearLayout column, adapterCard, statusCard, tabRow, stagedBox, editorList, diagPanel, unsavedTripBanner;
    private LinearLayout secDiagRoot, secDiagBody, secEtacsRoot, secEtacsBody, secToolsRoot, secToolsBody;
    private LinearLayout exportBox, backupRow, reportRow;
    private TextView secDiagHeader, secEtacsHeader, secToolsHeader;
    private TextView status, report, stagedLabel, adapterCaption, inspectionBanner;
    private EditText filterBox;
    private CheckBox modifiedOnlyBox;
    private Button themeBtn, action, copy, settings, save, saveKon, saveCuf, saveCsv, compare, presetsBtn, cherryPickBtn;
    private Button writeCustomBtn, writeVariantBtn, resetEditsBtn, toggleRawBtn;
    private Button tabSummary, tabCustom, tabVariant;
    private View restoreTile, inspectTile, libraryTile, historyTile, tripsTile;
    private ScrollView scroll;
    private boolean secDiagOpen = true, secEtacsOpen = true, secToolsOpen = true;
    private boolean btReady;
    private boolean suppressPickerSave;
    private int pickerSuppressGen;
    private int pendingProgrammaticPos = -1;
    private static final int MAX_BUNDLE_SUMMARY_CHARS = 32768;

    private String started = "", reportStatus = "", summaryText = "", activeStandaloneComparison = "", lastScanAdapterInfo = "";
    private byte[] pendingBytes;
    private boolean pendingExportOriginal;
    private int pendingExportReq;
    private String pendingExportFileName = "";
    private File pendingVaultZipFile;
    private File pendingTripBundleZipFile;
    private AlertDialog activeDialog;
    private MultiEcuScan.Report activeHealthReport;
    private ObdReadiness.Report activeReadiness;
    private ObdVehicleInfo.Report activeVehicleInfo;
    private BatteryTest.Report activeBatteryReport;
    private AdapterProfiler.Report activeAdapterProfile;
    private InspectionReport.Report activeInspection;
    private ReadinessAssistant.Report activeReadinessAssist;
    private TripRecorder.TripSummary activeTripSummary;
    private TripRecorder.LiveState activeTripLive;
    private EnhancedEngineScan.Report activeEnhancedEngine;
    private EtacsLiveData.Report activeEtacsLive;
    private String activeTripMetric = "Vehicle speed";
    private TripMapView.ViewState activeMapViewState;
    private String selectedTripProfileKey = "";
    private boolean pendingTripStartAfterPerm;
    private boolean activeTripUnsaved;
    private boolean tripRoadMapEnabled;
    private VehicleCheck.TelemetryFrame activeTelemetry;
    private LiveSessionLog activeLiveLog;
    private List<Parameter> selectedCustomPids = new ArrayList<>();
    private boolean showRawLog;
    private int activeTab = TAB_SUMMARY;
    private Spinner picker;
    private Session session;
    private boolean permissionNeeded;
    private boolean resumed;
    private int libraryScanToken;

    private final WriteSessionHost.Listener writeListener = new WriteSessionHost.Listener() {
        @Override public void onStatus(String text) {
            ui.post(() -> {
                if (resumed && WriteSessionHost.shared().isRunning()) {
                    setStatusText(text);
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
                    WriteSessionHost.shared().deferCompletion(this, completion);
                    return;
                }
                handleWriteCompletion(completion);
            });
        }
    };

    private final TripSessionHost.Listener tripListener = new TripSessionHost.Listener() {
        @Override public void onTripStatus(String text) {
            ui.post(() -> {
                if (resumed && TripSessionHost.shared().isRunning()) {
                    setStatusText(text);
                }
            });
        }

        @Override public void onTripProgress(TripRecorder.LiveState state, String summary) {
            ui.post(() -> {
                if (resumed && TripSessionHost.shared().isRunning()) {
                    activeTripLive = state;
                    if (summary != null && !summary.isEmpty()) summaryText = summary;
                    setStatusText("Trip recording · " + state.notificationLine());
                    renderReportView();
                }
            });
        }

        @Override public void onForegroundStateChanged(TripSessionHost.ForegroundState state) {
            ui.post(() -> {
                if (resumed && TripSessionHost.shared().isRunning()) {
                    renderReportView();
                }
            });
        }

        @Override public void onTripCompleted(TripSessionHost.Completion completion) {
            ui.post(() -> {
                if (isFinishing() || isDestroyed() || !resumed) {
                    TripSessionHost.shared().deferCompletion(this, completion);
                    return;
                }
                handleTripCompletion(completion);
            });
        }
    };

    private boolean isSessionActive() {
        return session != null || WriteSessionHost.shared().isRunning() || TripSessionHost.shared().isRunning();
    }

    private int dp(int n) { return Math.round(n * getResources().getDisplayMetrics().density); }

    private void trackDialog(AlertDialog d) {
        if (activeDialog != null && activeDialog != d && activeDialog.isShowing()) {
            try { activeDialog.dismiss(); } catch (RuntimeException ignored) {}
        }
        activeDialog = d;
    }

    private void dismissActiveDialog() {
        if (activeDialog != null) {
            try {
                if (activeDialog.isShowing()) activeDialog.dismiss();
            } catch (RuntimeException ignored) {}
            activeDialog = null;
        }
    }

    private AlertDialog.Builder dialog() {
        return new AlertDialog.Builder(this, theme.dialogTheme()) {
            @Override public AlertDialog show() {
                AlertDialog d = super.show();
                trackDialog(d);
                return d;
            }
        };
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
        b.setAllCaps(false); b.setText(text); b.setTextSize(14); b.setMinHeight(dp(46));
        b.setTextColor(fg);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setBackground(theme.ripplePanel(bg, dp(12)));
        b.setPadding(dp(14), dp(10), dp(14), dp(10));
        b.setStateListAnimator(null);
        b.setOnClickListener(listener);
        return b;
    }

    private Button makeOutlinedButton(String text, int fill, int stroke, int fg, View.OnClickListener listener) {
        Button b = makeButton(text, fill, fg, listener);
        b.setBackground(theme.rippleBordered(fill, stroke, dp(12), dp(1)));
        return b;
    }

    private View buildActionTile(String title, String subtitle, boolean highlight, View.OnClickListener listener) {
        LinearLayout tile = new LinearLayout(this);
        tile.setOrientation(LinearLayout.VERTICAL);
        tile.setGravity(Gravity.CENTER_VERTICAL);
        tile.setMinimumHeight(dp(64));
        tile.setPadding(dp(12), dp(10), dp(12), dp(10));
        tile.setBackground(theme.rippleBordered(
                highlight ? theme.accentSoft : theme.surface,
                highlight ? theme.accent : theme.border,
                dp(13), dp(1)));
        tile.setClickable(true);
        tile.setFocusable(true);
        tile.setOnClickListener(listener);

        TextView t = new TextView(this);
        t.setText(title);
        t.setTextSize(14);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setTextColor(highlight ? theme.accentSoftText : theme.textPrimary);
        tile.addView(t);

        TextView s = new TextView(this);
        s.setText(subtitle);
        s.setTextSize(11);
        s.setTextColor(theme.textSecondary);
        s.setPadding(0, dp(2), 0, 0);
        tile.addView(s);
        return tile;
    }

    private LinearLayout twoColRow(View left, View right, int topMarginDp) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
        rlp.topMargin = dp(topMarginDp);
        row.setLayoutParams(rlp);

        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(0, -1, 1f);
        row.addView(left, llp);

        LinearLayout.LayoutParams rlp2 = new LinearLayout.LayoutParams(0, -1, 1f);
        rlp2.leftMargin = dp(8);
        row.addView(right, rlp2);
        return row;
    }

    private LinearLayout createSection(String title, boolean openInitially, Runnable onToggle) {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(12), dp(10), dp(12), dp(12));
        root.setBackground(theme.borderedPanel(theme.surfaceMuted, theme.border, dp(16), dp(1)));
        add(root, 10);

        TextView hdr = new TextView(this);
        hdr.setText((openInitially ? "▾  " : "▸  ") + title);
        hdr.setTextSize(13);
        hdr.setTypeface(Typeface.DEFAULT_BOLD);
        hdr.setTextColor(theme.textPrimary);
        hdr.setPadding(dp(4), dp(4), dp(4), dp(4));
        hdr.setClickable(true);
        hdr.setFocusable(true);
        hdr.setOnClickListener(v -> onToggle.run());
        root.addView(hdr, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setVisibility(openInitially ? View.VISIBLE : View.GONE);
        root.addView(body, new LinearLayout.LayoutParams(-1, -2));

        root.setTag(new View[]{hdr, body});
        return root;
    }

    private void updateSectionVisibility(TextView header, LinearLayout body, String title, boolean open) {
        header.setText((open ? "▾  " : "▸  ") + title);
        body.setVisibility(open ? View.VISIBLE : View.GONE);
    }

    private Button tabButton(String text, int tabIndex) {
        Button b = makeButton(text, theme.accentSoft, theme.accentSoftText, v -> {
            activeTab = tabIndex;
            renderReportView();
        });
        b.setTextSize(13);
        b.setMinHeight(dp(40));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
        if (tabIndex > 0) lp.leftMargin = dp(6);
        tabRow.addView(b, lp);
        return b;
    }

    private void setStatusText(String text) {
        String shown = text == null ? "" : text;
        status.setText(shown);
        if (shown.isEmpty()) {
            statusCard.setVisibility(View.GONE);
            return;
        }
        statusCard.setVisibility(View.VISIBLE);
        String lower = shown.toLowerCase(Locale.ROOT);
        int fill = theme.surface;
        int stroke = theme.border;
        int fg = theme.textPrimary;
        if (lower.contains("failed") || lower.contains("blocked") || lower.contains("rejected")
                || lower.contains("mismatch") || lower.contains("could not") || lower.contains("unavailable")
                || lower.contains("outside safe") || lower.contains("zero rpm") || lower.contains("interrupted")) {
            fill = theme.rustBg;
            stroke = theme.rust;
            fg = theme.rust;
        } else if (lower.contains("complete") || lower.contains("verified") || lower.contains("written")
                || lower.contains("cleared") || lower.contains("responded") || lower.contains("matching reads")
                || lower.contains("confirmed")) {
            fill = theme.accentSoft;
            stroke = theme.accent;
            fg = theme.accentSoftText;
        } else if (lower.contains("cancelled") || lower.contains("stopped") || lower.contains("warning")
                || lower.contains("turn on bluetooth") || lower.contains("allow ")) {
            fill = theme.amberBg;
            stroke = theme.amberText;
            fg = theme.amberText;
        }
        statusCard.setBackground(theme.borderedPanel(fill, stroke, dp(13), dp(1)));
        status.setTextColor(fg);
    }

    @Override public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (!isSessionActive() && themeMode == UiTheme.MODE_AUTO) {
            UiTheme resolved = UiTheme.resolve(this, themeMode);
            if (resolved.dark != theme.dark) {
                libraryScanToken++;
                recreate();
            }
        }
    }

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        themeMode = prefs.getInt(PREF_THEME, UiTheme.MODE_AUTO);
        tripRoadMapEnabled = prefs.getBoolean(PREF_TRIP_ROAD_MAP, false);
        OsmTileCache.setRoadMapEnabled(tripRoadMapEnabled);
        theme = UiTheme.resolve(this, themeMode);

        scroll = new ScrollView(this);
        scroll.setBackgroundColor(theme.bg);
        if (Build.VERSION.SDK_INT >= 35) {
            scroll.setOnApplyWindowInsetsListener((v, w) -> {
                Insets i = w.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                v.setPadding(i.left, i.top, i.right, i.bottom);
                return w;
            });
        }
        column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setPadding(dp(16), dp(16), dp(16), dp(32));
        scroll.addView(column);
        setContentView(scroll);
        theme.applySystemBars(this);

        // 1. Compact Header Bar + Theme Switcher Pill
        LinearLayout headerRow = new LinearLayout(this);
        headerRow.setOrientation(LinearLayout.HORIZONTAL);
        headerRow.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        TextView brand = new TextView(this);
        brand.setText("DIAMOND CONTROLLER  ·  v" + VERSION);
        brand.setTextSize(11);
        brand.setTypeface(Typeface.DEFAULT_BOLD);
        brand.setTextColor(theme.accentSoftText);
        titleCol.addView(brand);

        TextView heading = new TextView(this);
        heading.setText("ASX Diagnostics & ETACS");
        heading.setTextSize(22);
        heading.setTypeface(Typeface.DEFAULT_BOLD);
        heading.setTextColor(theme.textPrimary);
        titleCol.addView(heading);
        headerRow.addView(titleCol, new LinearLayout.LayoutParams(0, -2, 1f));

        themeBtn = makeOutlinedButton("Theme: " + UiTheme.modeLabel(themeMode),
                theme.surface, theme.border, theme.textPrimary, v -> cycleTheme());
        themeBtn.setTextSize(12);
        themeBtn.setMinHeight(dp(36));
        themeBtn.setPadding(dp(12), dp(6), dp(12), dp(6));
        headerRow.addView(themeBtn, new LinearLayout.LayoutParams(-2, -2));
        add(headerRow, 0);

        // 2. Adapter Connection Card
        adapterCard = new LinearLayout(this);
        adapterCard.setOrientation(LinearLayout.VERTICAL);
        adapterCard.setPadding(dp(12), dp(10), dp(12), dp(12));
        adapterCard.setBackground(theme.borderedPanel(theme.surface, theme.border, dp(16), dp(1)));
        add(adapterCard, 12);

        adapterCaption = new TextView(this);
        adapterCaption.setText("Paired OBD-II Bluetooth adapter");
        adapterCaption.setTextSize(12);
        adapterCaption.setTypeface(Typeface.DEFAULT_BOLD);
        adapterCaption.setTextColor(theme.textSecondary);
        adapterCard.addView(adapterCaption);

        picker = new Spinner(this);
        picker.setMinimumHeight(dp(46));
        picker.setBackground(theme.borderedPanel(theme.surfaceMuted, theme.border, dp(11), dp(1)));
        picker.setPopupBackgroundDrawable(theme.borderedPanel(theme.surface, theme.border, dp(11), dp(1)));
        picker.setPrompt("Choose your OBD adapter");
        picker.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> parent, View view, int pos, long id) {
                if (suppressPickerSave) {
                    if (pos == pendingProgrammaticPos) {
                        suppressPickerSave = false;
                        pendingProgrammaticPos = -1;
                    }
                    return;
                }
                String addr = "";
                if (pos > 0 && pos - 1 < devices.size()) {
                    String a = devices.get(pos - 1).getAddress();
                    if (a != null && !a.isEmpty()) {
                        addr = a;
                        prefs.edit().putString(PREF_LAST_ADAPTER, addr).apply();
                    }
                }
                if (editor.onAdapterSelected(addr)) {
                    setStatusText("Adapter changed — direct ETACS write disabled until you re-read ETACS on this adapter.");
                    renderReportView();
                }
            }
            @Override public void onNothingSelected(AdapterView<?> parent) {}
        });
        LinearLayout.LayoutParams pickerLp = new LinearLayout.LayoutParams(-1, -2);
        pickerLp.topMargin = dp(6);
        adapterCard.addView(picker, pickerLp);

        LinearLayout connRow = new LinearLayout(this);
        connRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams connLp = new LinearLayout.LayoutParams(-1, -2);
        connLp.topMargin = dp(8);

        action = makeButton("Check adapter", theme.accent, theme.accentText,
                v -> startOrCancel(Mode.ADAPTER, null));
        connRow.addView(action, new LinearLayout.LayoutParams(0, -2, 1.3f));

        settings = makeOutlinedButton("Bluetooth", theme.surfaceMuted, theme.border, theme.textPrimary, v -> {
            try { startActivity(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS)); }
            catch (ActivityNotFoundException e) { setStatusText("Open Bluetooth settings on your phone."); }
        });
        LinearLayout.LayoutParams setLp = new LinearLayout.LayoutParams(0, -2, 1f);
        setLp.leftMargin = dp(8);
        connRow.addView(settings, setLp);
        adapterCard.addView(connRow, connLp);

        // 3. Status Banner (immediately below adapter card)
        statusCard = new LinearLayout(this);
        statusCard.setOrientation(LinearLayout.VERTICAL);
        statusCard.setPadding(dp(14), dp(11), dp(14), dp(11));
        statusCard.setBackground(theme.borderedPanel(theme.surface, theme.border, dp(13), dp(1)));
        status = new TextView(this);
        status.setTextSize(14);
        status.setTypeface(Typeface.DEFAULT_BOLD);
        status.setTextColor(theme.textPrimary);
        statusCard.addView(status);
        add(statusCard, 10);

        // 4. Collapsible Dashboard Sections
        secDiagRoot = createSection("Diagnostics (read-only)", secDiagOpen, () -> {
            secDiagOpen = !secDiagOpen;
            updateSectionVisibility(secDiagHeader, secDiagBody, "Diagnostics (read-only)", secDiagOpen);
        });
        View[] diagParts = (View[]) secDiagRoot.getTag();
        secDiagHeader = (TextView) diagParts[0];
        secDiagBody = (LinearLayout) diagParts[1];
        secDiagBody.addView(twoColRow(
                buildActionTile("Scan all ECUs", "10 CAN modules + OBD", true, v -> confirmHealthScan()),
                buildActionTile("Inspection report", "4-step PDF / HTML / MD", true, v -> confirmInspectionReport()),
                6));
        View tripRecTile = buildActionTile("Trip recorder (Continuous OBD + GPS)",
                "Records all PIDs + route until ignition OFF · maps, heatmaps & charts",
                true, v -> confirmTripRecorder());
        LinearLayout.LayoutParams tripLp = new LinearLayout.LayoutParams(-1, -2);
        tripLp.topMargin = dp(8);
        secDiagBody.addView(tripRecTile, tripLp);
        secDiagBody.addView(twoColRow(
                buildActionTile("Live sensors", "Core / Diesel / Ext / Custom", false, v -> chooseLivePreset()),
                buildActionTile("Engine snapshot", "All 32 PIDs + Boost", false, v -> startSession(Mode.SNAPSHOT, null)),
                8));
        secDiagBody.addView(twoColRow(
                buildActionTile("Trouble codes", "Mode 03 / 07 / 0A", false, v -> startSession(Mode.CODES, null)),
                buildActionTile("Readiness & Freeze", "01 01 monitors · Mode 02", false, v -> startSession(Mode.READINESS, null)),
                8));
        secDiagBody.addView(twoColRow(
                buildActionTile("Drive-cycle assist", "Live readiness tracker", false, v -> confirmReadinessAssist()),
                buildActionTile("Mode 09 ECU info", "VIN, CALID, CVN, IPT", false, v -> startSession(Mode.VEHICLE_INFO, null)),
                8));
        secDiagBody.addView(twoColRow(
                buildActionTile("Battery & Alternator", "Rest · crank · charge", false, v -> confirmBatteryTest()),
                buildActionTile("Adapter bench test", "AT matrix & write grade", false, v -> confirmAdapterBench()),
                8));
        secDiagBody.addView(twoColRow(
                buildActionTile("4N13 Enhanced PIDs", "Mode 21 DPF · Boost · Diff", false, v -> chooseEnhancedEngineMode()),
                buildActionTile("ETACS & Body Live", "Switches · Meter · A/C · ABS", false, v -> chooseEtacsLiveMode()),
                8));

        secEtacsRoot = createSection("ETACS Coding (8637A64x)", secEtacsOpen, () -> {
            secEtacsOpen = !secEtacsOpen;
            updateSectionVisibility(secEtacsHeader, secEtacsBody, "ETACS Coding (8637A64x)", secEtacsOpen);
        });
        View[] etacsParts = (View[]) secEtacsRoot.getTag();
        secEtacsHeader = (TextView) etacsParts[0];
        secEtacsBody = (LinearLayout) etacsParts[1];
        Button readEtacsBtn = makeButton("Read ETACS Variant + Custom", theme.accent, theme.accentText,
                v -> confirmEtacsRead(Mode.ETACS_FULL));
        LinearLayout.LayoutParams etLp = new LinearLayout.LayoutParams(-1, -2);
        etLp.topMargin = dp(6);
        secEtacsBody.addView(readEtacsBtn, etLp);
        secEtacsBody.addView(twoColRow(
                buildActionTile("Identify ETACS", "Part & SW ID only", false, v -> confirmEtacsRead(Mode.ETACS)),
                buildActionTile("Clear ETACS DTCs", "Service 14 FF 00", false, v -> confirmClearEtacsDtcs()),
                8));

        secToolsRoot = createSection("Backups & Offline Tools", secToolsOpen, () -> {
            secToolsOpen = !secToolsOpen;
            updateSectionVisibility(secToolsHeader, secToolsBody, "Backups & Offline Tools", secToolsOpen);
        });
        View[] toolParts = (View[]) secToolsRoot.getTag();
        secToolsHeader = (TextView) toolParts[0];
        secToolsBody = (LinearLayout) toolParts[1];
        tripsTile = buildActionTile("Saved trips (Trip Vault)",
                "Browse routes, interactive heatmaps, charts & exports offline",
                true, v -> openSavedTrips());
        LinearLayout.LayoutParams tripsLp = new LinearLayout.LayoutParams(-1, -2);
        tripsLp.topMargin = dp(6);
        secToolsBody.addView(tripsTile, tripsLp);
        secToolsBody.addView(twoColRow(
                buildActionTile("Trip trends & DPF", "Economy · regen intervals", false, v -> openTripTrends()),
                buildActionTile("Vault ZIP backup", "Export / import .zip", false, v -> chooseVaultBackupAction()),
                8));
        libraryTile = buildActionTile("Backup library", ".kon / .cuf profiles", false,
                v -> openBackupLibrary());
        historyTile = buildActionTile("Diagnostic history", "Past scans & diffs", false,
                v -> openDiagnosticHistory());
        secToolsBody.addView(twoColRow(libraryTile, historyTile, 8));
        inspectTile = buildActionTile("Inspect / edit offline", "Open .kon / .cuf / .txt", false,
                v -> openDocument(REQ_LOAD_FILE));
        restoreTile = buildActionTile("Restore backup", "Write .kon / .cuf to car", false,
                v -> openDocument(REQ_RESTORE_FILE));
        secToolsBody.addView(twoColRow(inspectTile, restoreTile, 8));

        inspectionBanner = new TextView(this);
        inspectionBanner.setTextSize(13);
        inspectionBanner.setTypeface(Typeface.DEFAULT_BOLD);
        inspectionBanner.setPadding(dp(14), dp(11), dp(14), dp(11));
        inspectionBanner.setVisibility(View.GONE);
        add(inspectionBanner, 10);

        // 5. Staged changes banner (appears whenever Custom or Variant has edits)
        stagedBox = new LinearLayout(this);
        stagedBox.setOrientation(LinearLayout.VERTICAL);
        stagedBox.setPadding(dp(14), dp(14), dp(14), dp(14));
        stagedBox.setBackground(theme.borderedPanel(theme.amberBg, theme.amberText, dp(14), dp(1)));
        stagedLabel = new TextView(this);
        stagedLabel.setTextSize(14);
        stagedLabel.setTextColor(theme.amberText);
        stagedLabel.setTypeface(Typeface.DEFAULT_BOLD);
        stagedBox.addView(stagedLabel);

        LinearLayout.LayoutParams btnLp = new LinearLayout.LayoutParams(-1, -2);
        btnLp.topMargin = dp(8);
        writeCustomBtn = makeButton("Write Custom changes to car", theme.accent, theme.accentText,
                v -> requestWrite(EtacsCatalog.Bank.CUSTOM, editor.stagedCustom, false, null));
        stagedBox.addView(writeCustomBtn, btnLp);
        writeVariantBtn = makeButton("Write Variant changes to car (reboots ETACS)", theme.rust, Color.WHITE,
                v -> requestWrite(EtacsCatalog.Bank.VARIANT, editor.stagedVariant, false, null));
        stagedBox.addView(writeVariantBtn, btnLp);
        resetEditsBtn = makeOutlinedButton("Reset staged changes", theme.surface, theme.border, theme.textPrimary,
                v -> resetStagedChanges());
        stagedBox.addView(resetEditsBtn, btnLp);
        add(stagedBox, 10);

        // 6. Editor Tabs & Filter
        tabRow = new LinearLayout(this);
        tabRow.setOrientation(LinearLayout.HORIZONTAL);
        tabSummary = tabButton("Summary", TAB_SUMMARY);
        tabCustom = tabButton("Custom", TAB_CUSTOM);
        tabVariant = tabButton("Variant", TAB_VARIANT);
        add(tabRow, 10);

        filterBox = new EditText(this);
        filterBox.setHint("Search settings (e.g. mirror, wiper, drl, lock…)");
        filterBox.setHintTextColor(theme.textSecondary);
        filterBox.setSingleLine(true);
        filterBox.setTextSize(14);
        filterBox.setTextColor(theme.textPrimary);
        filterBox.setPadding(dp(14), dp(11), dp(14), dp(11));
        filterBox.setBackground(theme.borderedPanel(theme.surface, theme.border, dp(12), dp(1)));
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
        modifiedOnlyBox.setTextColor(theme.textPrimary);
        modifiedOnlyBox.setButtonTintList(ColorStateList.valueOf(theme.accent));
        modifiedOnlyBox.setOnCheckedChangeListener((btn, checked) -> {
            if (activeTab != TAB_SUMMARY) renderEditorList();
        });
        add(modifiedOnlyBox, 4);

        presetsBtn = makeOutlinedButton("Apply coding preset / recipe…",
                theme.accentSoft, theme.accent, theme.accentSoftText, v -> showPresetPicker());
        presetsBtn.setTextSize(13);
        presetsBtn.setMinHeight(dp(42));
        add(presetsBtn, 6);

        cherryPickBtn = makeOutlinedButton("Cherry-pick settings from backup…",
                theme.surface, theme.border, theme.textPrimary, v -> openBackupCherryPick());
        cherryPickBtn.setTextSize(13);
        cherryPickBtn.setMinHeight(dp(42));
        add(cherryPickBtn, 6);

        editorList = new LinearLayout(this);
        editorList.setOrientation(LinearLayout.VERTICAL);
        add(editorList, 6);

        // 7. Visual / Raw Log Toggle + Diagnostic Cards + Monospace Log
        toggleRawBtn = makeOutlinedButton("Show raw log", theme.accentSoft, theme.accent, theme.accentSoftText, v -> {
            showRawLog = !showRawLog;
            renderReportView();
        });
        toggleRawBtn.setTextSize(13);
        toggleRawBtn.setMinHeight(dp(40));
        add(toggleRawBtn, 8);

        unsavedTripBanner = new LinearLayout(this);
        unsavedTripBanner.setOrientation(LinearLayout.VERTICAL);
        unsavedTripBanner.setPadding(dp(12), dp(10), dp(12), dp(10));
        unsavedTripBanner.setBackground(theme.borderedPanel(theme.rustBg, theme.rust, dp(13), dp(1)));
        unsavedTripBanner.setVisibility(View.GONE);
        add(unsavedTripBanner, 8);

        diagPanel = new LinearLayout(this);
        diagPanel.setOrientation(LinearLayout.VERTICAL);
        add(diagPanel, 6);

        report = label("", 13, theme.logText, false, 8);
        report.setTypeface(Typeface.MONOSPACE);
        report.setPadding(dp(14), dp(14), dp(14), dp(14));
        report.setBackground(theme.borderedPanel(theme.logBg, theme.border, dp(14), dp(1)));
        report.setTextIsSelectable(true);

        // 8. Compact Export & Compare Bar
        exportBox = new LinearLayout(this);
        exportBox.setOrientation(LinearLayout.VERTICAL);
        add(exportBox, 10);

        saveKon = makeOutlinedButton("Save .kon backup", theme.accentSoft, theme.accent, theme.accentSoftText,
                v -> exportCodingBackup(true, editor.liveSessionCapture && !editor.exportedKon));
        saveCuf = makeOutlinedButton("Save .cuf backup", theme.accentSoft, theme.accent, theme.accentSoftText,
                v -> exportCodingBackup(false, editor.liveSessionCapture && !editor.exportedCuf));
        backupRow = twoColRow(saveKon, saveCuf, 0);
        exportBox.addView(backupRow);

        saveCsv = makeOutlinedButton("Export live CSV log", theme.accentSoft, theme.accent, theme.accentSoftText,
                v -> exportLiveCsv());
        LinearLayout.LayoutParams csvLp = new LinearLayout.LayoutParams(-1, -2);
        csvLp.topMargin = dp(8);
        exportBox.addView(saveCsv, csvLp);

        copy = makeOutlinedButton("Copy results", theme.surface, theme.border, theme.textPrimary, v -> {
            ClipboardManager cm = getSystemService(ClipboardManager.class);
            cm.setPrimaryClip(ClipData.newPlainText("Diamond Controller " + VERSION, fullReportText()));
            if (Build.VERSION.SDK_INT < 33) Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show();
        });
        save = makeOutlinedButton("Save text report", theme.surface, theme.border, theme.textPrimary,
                v -> exportTextReport());
        reportRow = twoColRow(copy, save, 8);
        exportBox.addView(reportRow);

        compare = makeOutlinedButton("Compare with saved file", theme.surface, theme.border, theme.textPrimary,
                v -> openDocument(REQ_COMPARE_FILE));
        LinearLayout.LayoutParams cmpLp = new LinearLayout.LayoutParams(-1, -2);
        cmpLp.topMargin = dp(8);
        exportBox.addView(compare, cmpLp);

        label("Park with ignition ON & engine OFF (0 RPM / 0 km/h, 11.5–15.5 V) before ETACS writes. Variant writes reboot ETACS and reset Custom coding.",
                12, theme.textSecondary, false, 14);

        if (saved != null) {
            started = saved.getString("started", "");
            reportStatus = saved.getString("reportStatus", "");
            summaryText = saved.getString("summaryText", "");
            activeTab = saved.getInt("activeTab", TAB_SUMMARY);
            Etacs.Capture restored = restoreCapture(saved);
            boolean restoredLive = saved.getBoolean("liveCap", false);
            String restoredAdapter = saved.getString("cap_adapter", "");
            editor.loadCapture(restored, restoredLive, true, restoredAdapter);
            editor.exportedKon = saved.getBoolean("expKon", false);
            editor.exportedCuf = saved.getBoolean("expCuf", false);
            pendingExportOriginal = saved.getBoolean("pendExpOrig", false);
            pendingExportReq = saved.getInt("pendExpReq", 0);
            pendingExportFileName = saved.getString("pendExpName", "");
            showRawLog = saved.getBoolean("showRawLog", false);
            secDiagOpen = saved.getBoolean("secDiagOpen", true);
            secEtacsOpen = saved.getBoolean("secEtacsOpen", true);
            secToolsOpen = saved.getBoolean("secToolsOpen", true);
            updateSectionVisibility(secDiagHeader, secDiagBody, "Diagnostics (read-only)", secDiagOpen);
            updateSectionVisibility(secEtacsHeader, secEtacsBody, "ETACS Coding (8637A64x)", secEtacsOpen);
            updateSectionVisibility(secToolsHeader, secToolsBody, "Backups & Offline Tools", secToolsOpen);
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
            long diagToken = saved.getLong("diagToken", 0L);
            RetainedDiagnostics.Snapshot diagSnap = RetainedDiagnostics.shared().restore(diagToken);
            if (diagSnap != null) {
                activeHealthReport = diagSnap.health;
                activeReadiness = diagSnap.readiness;
                activeVehicleInfo = diagSnap.vehicleInfo;
                boolean batteryWasRunning = diagSnap.battery != null && diagSnap.battery.running;
                activeBatteryReport = batteryWasRunning ? diagSnap.battery.stopped() : diagSnap.battery;
                activeAdapterProfile = diagSnap.adapterProfile;
                activeInspection = diagSnap.inspection;
                boolean readinessWasRunning = diagSnap.readinessAssist != null && diagSnap.readinessAssist.running;
                activeReadinessAssist = readinessWasRunning
                        ? diagSnap.readinessAssist.stopped() : diagSnap.readinessAssist;
                activeTelemetry = diagSnap.telemetry;
                activeLiveLog = diagSnap.liveLog;
                activeTripSummary = diagSnap.tripSummary;
                boolean enhancedWasRunning = diagSnap.enhancedEngine != null && diagSnap.enhancedEngine.liveActive;
                activeEnhancedEngine = enhancedWasRunning
                        ? diagSnap.enhancedEngine.stopped("Live watch stopped when the screen closed.") : diagSnap.enhancedEngine;
                boolean etacsLiveWasRunning = diagSnap.etacsLive != null && diagSnap.etacsLive.liveActive;
                activeEtacsLive = etacsLiveWasRunning
                        ? diagSnap.etacsLive.stopped("Live watch stopped when the screen closed.") : diagSnap.etacsLive;
                if (batteryWasRunning && activeBatteryReport != null) {
                    summaryText = activeBatteryReport.text;
                } else if (readinessWasRunning && activeReadinessAssist != null) {
                    summaryText = activeReadinessAssist.text;
                } else if (enhancedWasRunning && activeEnhancedEngine != null) {
                    summaryText = activeEnhancedEngine.text;
                } else if (etacsLiveWasRunning && activeEtacsLive != null) {
                    summaryText = activeEtacsLive.text;
                } else if (saved.getBoolean("summaryFromRetained", false)) {
                    String restoredSum = restoredSummaryFromRetained();
                    if (!restoredSum.isEmpty()) summaryText = restoredSum;
                }
            }
            String savedVaultZip = saved.getString("pendVaultZip", "");
            if (!savedVaultZip.isEmpty()) {
                File f = new File(savedVaultZip);
                if (f.isFile()) pendingVaultZipFile = f;
            }
            String savedBundleZip = saved.getString("pendBundleZip", "");
            if (!savedBundleZip.isEmpty()) {
                File f = new File(savedBundleZip);
                if (f.isFile()) pendingTripBundleZipFile = f;
            }
            activeTripMetric = saved.getString("tripMetric", "Vehicle speed");
            selectedTripProfileKey = saved.getString("selTripProfile", "");
            pendingTripStartAfterPerm = saved.getBoolean("pendTripStart", false);
            TripRecorder.TripSummary rec = RetainedDiagnostics.shared().unsavedTripRecovery();
            activeTripUnsaved = (activeTripSummary != null && activeTripSummary.savedFileName.isEmpty()
                    && (activeTripSummary == rec || saved.getBoolean("tripUnsaved", false)));
            if (activeTripUnsaved && rec == null && activeTripSummary != null) {
                RetainedDiagnostics.shared().setUnsavedTripRecovery(activeTripSummary);
            }
            activeStandaloneComparison = saved.getString("standaloneCmp", "");
            lastScanAdapterInfo = saved.getString("lastAdapterInfo", "");
            setStatusText(saved.getString("status", ""));
        } else {
            setStatusText("");
        }
        renderReportView();
    }

    private String restoredSummaryFromRetained() {
        if (activeEtacsLive != null && activeEtacsLive.text != null && !activeEtacsLive.text.isEmpty()) {
            return activeEtacsLive.text;
        }
        if (activeEnhancedEngine != null && activeEnhancedEngine.text != null && !activeEnhancedEngine.text.isEmpty()) {
            return activeEnhancedEngine.text;
        }
        if (activeBatteryReport != null && activeBatteryReport.text != null && !activeBatteryReport.text.isEmpty()) {
            return activeBatteryReport.text;
        }
        if (activeReadinessAssist != null && activeReadinessAssist.text != null && !activeReadinessAssist.text.isEmpty()) {
            return activeReadinessAssist.text;
        }
        if (activeInspection != null && activeInspection.text != null && !activeInspection.text.isEmpty()) {
            return activeInspection.text;
        }
        if (activeTripSummary != null) {
            return formatTripPlainText(activeTripSummary);
        }
        return "";
    }

    private void clearDiagnosticResults() {
        activeHealthReport = null;
        activeReadiness = null;
        activeVehicleInfo = null;
        activeBatteryReport = null;
        activeAdapterProfile = null;
        activeInspection = null;
        activeReadinessAssist = null;
        activeTripSummary = null;
        activeTripLive = null;
        activeEnhancedEngine = null;
        activeEtacsLive = null;
        activeMapViewState = null;
        activeTripUnsaved = false;
        activeTelemetry = null;
        activeLiveLog = null;
        activeStandaloneComparison = "";
        lastScanAdapterInfo = "";
        showRawLog = false;
        RetainedDiagnostics.shared().clear();
        RetainedDiagnostics.shared().cancelAllPendingTripExports();
        RetainedDiagnostics.clearPendingCsv(getCacheDir());
        RetainedDiagnostics.clearPendingHtml(getCacheDir());
        RetainedDiagnostics.clearPendingPdf(getCacheDir());
        RetainedDiagnostics.clearPendingMarkdown(getCacheDir());
        RetainedDiagnostics.clearPendingTrendsMarkdown(getCacheDir());
        RetainedDiagnostics.clearPendingGpx(getCacheDir());
        RetainedDiagnostics.clearPendingText(getCacheDir());
        RetainedDiagnostics.deleteFileQuietly(pendingVaultZipFile);
        pendingVaultZipFile = null;
        RetainedDiagnostics.deleteFileQuietly(pendingTripBundleZipFile);
        pendingTripBundleZipFile = null;
        RetainedDiagnostics.cleanupStalePendingZips(getCacheDir(), null, null);
    }

    private boolean canPresentDialog() {
        return resumed && !isFinishing() && !isDestroyed();
    }

    private void cycleTheme() {
        if (isSessionActive()) {
            Toast.makeText(this, "Stop the active session before switching theme.", Toast.LENGTH_SHORT).show();
            return;
        }
        libraryScanToken++;
        themeMode = UiTheme.nextMode(themeMode);
        prefs.edit().putInt(PREF_THEME, themeMode).apply();
        recreate();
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
            inspectionBanner.setBackground(theme.borderedPanel(theme.rustBg, theme.rust, dp(12), dp(1)));
            inspectionBanner.setTextColor(theme.rust);
            inspectionBanner.setText("Damaged coding file (CRC or copy check failed) · inspection only. Editing, exporting, and writing are disabled.");
            inspectionBanner.setVisibility(View.VISIBLE);
        } else if (showTabs && !cap.hasKnownSupportedPart()) {
            inspectionBanner.setBackground(theme.borderedPanel(theme.amberBg, theme.amberText, dp(12), dp(1)));
            inspectionBanner.setTextColor(theme.amberText);
            inspectionBanner.setText("ETACS part number is missing or unsupported · inspection only. Direct writing is disabled.");
            inspectionBanner.setVisibility(View.VISIBLE);
        } else if (showTabs && !editor.liveSessionCapture) {
            inspectionBanner.setBackground(theme.borderedPanel(theme.accentSoft, theme.accent, dp(12), dp(1)));
            inspectionBanner.setTextColor(theme.accentSoftText);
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
        presetsBtn.setVisibility(showEditor && editor.canEditOffline() ? View.VISIBLE : View.GONE);
        cherryPickBtn.setVisibility(showEditor && editor.canEditOffline() ? View.VISIBLE : View.GONE);
        if (showEditor) {
            presetsBtn.setText(activeTab == TAB_CUSTOM
                    ? "Apply Custom preset / recipe…"
                    : "Apply Variant preset / recipe…");
            cherryPickBtn.setText(activeTab == TAB_CUSTOM
                    ? "Cherry-pick Custom settings from backup…"
                    : "Cherry-pick Variant settings from backup…");
        }
        editorList.setVisibility(showEditor ? View.VISIBLE : View.GONE);

        boolean hasVisualCards = !showEditor
                && (activeTelemetry != null || activeHealthReport != null || activeReadiness != null
                || activeVehicleInfo != null || activeBatteryReport != null
                || activeAdapterProfile != null || activeInspection != null || activeReadinessAssist != null
                || activeTripSummary != null || activeTripLive != null
                || activeEnhancedEngine != null || activeEtacsLive != null);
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
        renderUnsavedTripBanner(idle, showEditor);

        boolean idleWithReport = idle && !summaryText.isEmpty();
        boolean canExport = idle && editor.canExportCoding();
        boolean showKon = canExport && cap.hasVariant();
        boolean showCuf = canExport && cap.hasCustom();
        boolean showCsv = idle && activeLiveLog != null && activeLiveLog.rowCount() > 0;
        boolean canCompare = idleWithReport && (CustomComparison.supported(summaryText) || hasCapture);

        saveKon.setVisibility(showKon ? View.VISIBLE : View.GONE);
        saveCuf.setVisibility(showCuf ? View.VISIBLE : View.GONE);
        ((LinearLayout.LayoutParams) saveCuf.getLayoutParams()).leftMargin = (showKon && showCuf) ? dp(8) : 0;
        backupRow.setVisibility((showKon || showCuf) ? View.VISIBLE : View.GONE);
        saveCsv.setVisibility(showCsv ? View.VISIBLE : View.GONE);
        if (showCsv) {
            int retained = activeLiveLog.rowCount();
            int total = activeLiveLog.totalFrameCount();
            saveCsv.setText(activeLiveLog.isCapped()
                    ? "Export live CSV log (latest " + retained + " of " + total + " samples)"
                    : "Export live CSV log (" + retained + (retained == 1 ? " sample)" : " samples)"));
        }
        reportRow.setVisibility(idleWithReport ? View.VISIBLE : View.GONE);
        compare.setVisibility(canCompare ? View.VISIBLE : View.GONE);
        exportBox.setVisibility((showKon || showCuf || showCsv || idleWithReport) ? View.VISIBLE : View.GONE);

        if (showKon) {
            saveKon.setText(editor.liveSessionCapture && !editor.exportedKon
                    ? "Save original .kon"
                    : (hasVariantEdits() ? "Export edited .kon"
                    : (editor.exportedKon ? "Save .kon ✓" : "Save .kon backup")));
        }
        if (showCuf) {
            saveCuf.setText(editor.liveSessionCapture && !editor.exportedCuf
                    ? "Save original .cuf"
                    : (hasCustomEdits() ? "Export edited .cuf"
                    : (editor.exportedCuf ? "Save .cuf ✓" : "Save .cuf backup")));
        }
    }

    private void renderUnsavedTripBanner(boolean idle, boolean showEditor) {
        if (unsavedTripBanner == null) return;
        TripRecorder.TripSummary rec = RetainedDiagnostics.shared().unsavedTripRecovery();
        boolean showingRecoveryCard = !showEditor && !showRawLog
                && !TripSessionHost.shared().isRunning()
                && activeTripSummary == rec && rec != null;
        if (!idle || rec == null || showingRecoveryCard) {
            unsavedTripBanner.setVisibility(View.GONE);
            unsavedTripBanner.removeAllViews();
            return;
        }
        unsavedTripBanner.removeAllViews();
        unsavedTripBanner.setVisibility(View.VISIBLE);

        TextView title = new TextView(this);
        title.setText("UNSAVED TRIP IN MEMORY · " + rec.headline());
        title.setTextSize(13);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(theme.rust);
        unsavedTripBanner.addView(title);

        TextView detail = new TextView(this);
        detail.setText(rec.totalSamples + " samples · " + rec.gpsFixCount + " GPS fixes · Vault write failed earlier. Your recording is preserved until saved or discarded.");
        detail.setTextSize(12);
        detail.setTextColor(theme.textSecondary);
        detail.setPadding(0, dp(3), 0, 0);
        unsavedTripBanner.addView(detail);

        Button openBtn = makeButton("Open unsaved trip", theme.rust, Color.WHITE, v -> {
            clearDiagnosticResults();
            loadCaptureIntoEditor(null, false, true);
            activeTripSummary = rec;
            activeTripUnsaved = true;
            started = rec.startedIso;
            reportStatus = "Viewing unsaved trip recovery copy.";
            summaryText = formatTripPlainText(rec);
            activeTab = TAB_SUMMARY;
            showRawLog = false;
            setStatusText("Recovered unsaved trip (" + rec.totalSamples + " samples). Tap Retry save or Export.");
            renderReportView();
        });
        openBtn.setTextSize(12);
        openBtn.setMinHeight(dp(38));

        Button retryBtn = makeOutlinedButton("Retry save", theme.surface, theme.rust, theme.rust,
                v -> retrySaveTripToVault(rec));
        retryBtn.setTextSize(12);
        retryBtn.setMinHeight(dp(38));
        unsavedTripBanner.addView(twoColRow(openBtn, retryBtn, 8));

        Button exportBtn = makeOutlinedButton("Export…", theme.surface, theme.border, theme.textPrimary,
                v -> showTripExportPicker(rec));
        exportBtn.setTextSize(12);
        exportBtn.setMinHeight(dp(36));

        Button discardBtn = makeOutlinedButton("Discard", theme.surface, theme.border, theme.textSecondary,
                v -> confirmDiscardUnsavedTrip(rec));
        discardBtn.setTextSize(12);
        discardBtn.setMinHeight(dp(36));
        unsavedTripBanner.addView(twoColRow(exportBtn, discardBtn, 6));
    }

    private void confirmDiscardUnsavedTrip(TripRecorder.TripSummary rec) {
        if (rec == null || !canPresentDialog()) return;
        dialog()
                .setTitle("Discard unsaved trip?")
                .setMessage("Permanently discard the unsaved trip (" + rec.headline() + ", " + rec.totalSamples
                        + " samples)? It has not been saved to Trip Vault and cannot be recovered.")
                .setNegativeButton("Keep", null)
                .setPositiveButton("Discard", (d, w) -> {
                    if (RetainedDiagnostics.shared().unsavedTripRecovery() == rec) {
                        RetainedDiagnostics.shared().clearUnsavedTripRecovery();
                    }
                    if (activeTripSummary == rec) {
                        activeTripSummary = null;
                        activeTripUnsaved = false;
                        summaryText = "";
                    }
                    setStatusText("Unsaved trip discarded.");
                    renderReportView();
                })
                .show();
    }

    private void renderDiagPanel() {
        diagPanel.removeAllViews();
        if (TripSessionHost.shared().isRunning() && activeTripLive != null) {
            renderTripLiveCards(activeTripLive);
        } else if (activeTripSummary != null) {
            renderTripSummaryCards(activeTripSummary);
        } else if (activeTripLive != null) {
            renderTripLiveCards(activeTripLive);
        } else if (activeEnhancedEngine != null) {
            EnhancedDiagUi.renderEnhancedEngineCard(this, diagPanel, theme, activeEnhancedEngine,
                    () -> exportEnhancedTextReport(activeEnhancedEngine.text, activeEnhancedEngine.suggestedFileName()));
        } else if (activeEtacsLive != null) {
            EnhancedDiagUi.renderEtacsLiveCard(this, diagPanel, theme, activeEtacsLive,
                    () -> exportEnhancedTextReport(activeEtacsLive.text, activeEtacsLive.suggestedFileName()));
        } else if (activeInspection != null) {
            renderInspectionCards(activeInspection);
        } else if (activeAdapterProfile != null) {
            renderAdapterProfileCards(activeAdapterProfile);
        } else if (activeReadinessAssist != null) {
            renderReadinessAssistCards(activeReadinessAssist);
        } else if (activeBatteryReport != null) {
            renderBatteryCards(activeBatteryReport);
        } else if (activeVehicleInfo != null) {
            renderVehicleInfoCards(activeVehicleInfo);
        } else if (activeTelemetry != null) {
            renderTelemetryCards(activeTelemetry);
        } else if (activeReadiness != null) {
            renderReadinessCards(activeReadiness);
        } else if (activeHealthReport != null) {
            renderHealthCards(activeHealthReport);
        }
    }

    private void renderTripLiveCards(TripRecorder.LiveState live) {
        TripSessionHost.ForegroundState fgState = TripSessionHost.shared().foregroundState();
        boolean fgWarn = fgState == TripSessionHost.ForegroundState.UNAVAILABLE;
        LinearLayout banner = new LinearLayout(this);
        banner.setOrientation(LinearLayout.VERTICAL);
        banner.setPadding(dp(14), dp(12), dp(14), dp(12));
        banner.setBackground(theme.borderedPanel(
                fgWarn ? theme.amberBg : theme.accentSoft,
                fgWarn ? theme.amberText : theme.accent, dp(14), dp(1)));

        TextView head = new TextView(this);
        head.setText("● RECORDING TRIP · " + TripRecorder.formatDuration(live.elapsedMs)
                + " · " + String.format(Locale.ROOT, "%.2f km", live.distanceKm));
        head.setTextSize(15);
        head.setTypeface(Typeface.DEFAULT_BOLD);
        head.setTextColor(fgWarn ? theme.amberText : theme.accentSoftText);
        banner.addView(head);

        TextView sub = new TextView(this);
        sub.setText(String.format(Locale.ROOT,
                "Speed %s · RPM %s · %s\n%d samples · %d GPS fixes · %d alerts\n%s",
                live.formattedSpeed(), live.formattedRpm(), live.gpsStatus,
                live.totalSamples, live.gpsFixCount, live.alertCount,
                TripSessionHost.foregroundBannerText(fgState)));
        sub.setTextSize(12);
        sub.setTextColor(theme.textSecondary);
        sub.setPadding(0, dp(4), 0, 0);
        banner.addView(sub);
        diagPanel.addView(banner, new LinearLayout.LayoutParams(-1, -2));

        if (!live.latestAlert.isEmpty()) {
            LinearLayout alertBox = new LinearLayout(this);
            alertBox.setOrientation(LinearLayout.VERTICAL);
            alertBox.setPadding(dp(12), dp(10), dp(12), dp(10));
            alertBox.setBackground(theme.borderedPanel(theme.amberBg, theme.amberText, dp(12), dp(1)));
            LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(-1, -2);
            alp.topMargin = dp(8);
            alertBox.setLayoutParams(alp);
            TextView at = new TextView(this);
            at.setText("Latest alert: " + live.latestAlert);
            at.setTextSize(12);
            at.setTypeface(Typeface.DEFAULT_BOLD);
            at.setTextColor(theme.amberText);
            alertBox.addView(at);
            diagPanel.addView(alertBox);
        }

        if (!live.latestItems.isEmpty()) {
            LinearLayout gridCard = new LinearLayout(this);
            gridCard.setOrientation(LinearLayout.VERTICAL);
            gridCard.setPadding(dp(14), dp(12), dp(14), dp(12));
            gridCard.setBackground(theme.borderedPanel(theme.surface, theme.border, dp(14), dp(1)));
            LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(-1, -2);
            glp.topMargin = dp(8);
            gridCard.setLayoutParams(glp);

            TextView gt = new TextView(this);
            gt.setText("Live Channels (" + live.latestItems.size() + " active)");
            gt.setTextSize(13);
            gt.setTypeface(Typeface.DEFAULT_BOLD);
            gt.setTextColor(theme.textPrimary);
            gridCard.addView(gt);

            for (VehicleCheck.TelemetryItem item : live.latestItems) {
                addKeyValueRow(gridCard, item.label, item.value, true);
            }
            diagPanel.addView(gridCard);
        }
    }

    private void renderTripSummaryCards(TripRecorder.TripSummary trip) {
        LinearLayout banner = new LinearLayout(this);
        banner.setOrientation(LinearLayout.VERTICAL);
        banner.setPadding(dp(14), dp(12), dp(14), dp(12));
        boolean unsaved = (activeTripUnsaved || trip == RetainedDiagnostics.shared().unsavedTripRecovery())
                && trip.savedFileName.isEmpty();
        boolean hasAlerts = !trip.alertEvents.isEmpty() || trip.truncated;
        banner.setBackground(theme.borderedPanel(
                unsaved ? theme.rustBg : (hasAlerts ? theme.amberBg : theme.accentSoft),
                unsaved ? theme.rust : (hasAlerts ? theme.amberText : theme.accent), dp(14), dp(1)));

        TextView head = new TextView(this);
        head.setText((unsaved ? "UNSAVED Trip Report · " : "Trip Report · ") + trip.headline());
        head.setTextSize(15);
        head.setTypeface(Typeface.DEFAULT_BOLD);
        head.setTextColor(unsaved ? theme.rust : (hasAlerts ? theme.amberText : theme.accentSoftText));
        banner.addView(head);

        StringBuilder subSb = new StringBuilder();
        subSb.append(TripRecorder.formatVehicleDisplayLabel(
                trip.profileKey, trip.maskedVin, vehicleNickname(trip.profileKey)));
        subSb.append('\n').append(trip.startedIso).append(" → ").append(trip.endedIso);
        subSb.append('\n').append("Stopped: ").append(trip.stopReason);
        subSb.append(String.format(Locale.ROOT, "\n%d samples (%.2f Hz) · %d unique GPS fixes · %d alerts",
                trip.totalSamples, trip.sampleRateHz, trip.gpsFixCount, trip.totalObservedAlerts));
        if (trip.totalObservedAlerts > trip.alertEvents.size()) {
            subSb.append(" (").append(trip.alertEvents.size()).append(" retained)");
        }
        if (!trip.distanceSource.isEmpty()) {
            subSb.append("\nDistance source: ").append(trip.distanceSource);
        }
        if (unsaved) {
            subSb.append("\nNOT SAVED to Trip Vault (disk write failed) — tap Retry save or Export now.");
        } else if (!trip.savedFileName.isEmpty()) {
            subSb.append("\nSaved in Trip Vault: ").append(trip.savedFileName);
        }
        if (!trip.tags.isEmpty()) {
            subSb.append("\nTags: ").append(trip.tags);
        }
        if (!trip.notes.isEmpty()) {
            subSb.append("\nNotes: ").append(trip.notes);
        }
        TextView sub = new TextView(this);
        sub.setText(subSb.toString());
        sub.setTextSize(12);
        sub.setTextColor(theme.textSecondary);
        sub.setPadding(0, dp(4), 0, 0);
        banner.addView(sub);

        if (unsaved) {
            Button retrySaveBtn = makeButton(
                    "Retry save to Trip Vault",
                    theme.rust, Color.WHITE, v -> retrySaveTripToVault(trip));
            Button discardBtn = makeOutlinedButton(
                    "Discard unsaved",
                    theme.surface, theme.rust, theme.rust, v -> confirmDiscardUnsavedTrip(trip));
            banner.addView(twoColRow(retrySaveBtn, discardBtn, 10));
        }

        Button downloadAllBtn = makeButton(
                trip.hasGpsTrack()
                        ? "Download All 5 Report Files (.zip)"
                        : "Download All 4 Report Files (.zip)",
                theme.accent, theme.accentText, v -> exportTripBundleZip(trip));
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(-1, -2);
        dlp.topMargin = dp(unsaved ? 6 : 10);
        banner.addView(downloadAllBtn, dlp);

        Button exportTripBtn = makeOutlinedButton(
                "Export Single Format (HTML / PDF / MD / CSV / GPX)…",
                theme.surface, theme.border, theme.textPrimary, v -> showTripExportPicker(trip));
        exportTripBtn.setTextSize(13);
        exportTripBtn.setMinHeight(dp(40));
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(-1, -2);
        elp.topMargin = dp(6);
        banner.addView(exportTripBtn, elp);

        Button vaultBtn = makeOutlinedButton(
                "Browse Saved Trips…",
                theme.surface, theme.border, theme.textPrimary, v -> openSavedTrips());
        vaultBtn.setTextSize(13);
        vaultBtn.setMinHeight(dp(40));
        if (!unsaved && !trip.savedFileName.isEmpty()) {
            Button notesBtn = makeOutlinedButton(
                    trip.tags.isEmpty() && trip.notes.isEmpty() ? "Add notes / tags…" : "Edit notes / tags…",
                    theme.surface, theme.border, theme.textPrimary, v -> openEditTripNotes(trip));
            notesBtn.setTextSize(13);
            notesBtn.setMinHeight(dp(40));
            banner.addView(twoColRow(notesBtn, vaultBtn, 6));
        } else {
            LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(-1, -2);
            vlp.topMargin = dp(6);
            banner.addView(vaultBtn, vlp);
        }

        diagPanel.addView(banner, new LinearLayout.LayoutParams(-1, -2));

        // Route Heatmap Card
        if (trip.hasGpsTrack()) {
            List<String> metrics = trip.availableHeatmapMetrics();
            String chosen = activeTripMetric;
            if (!metrics.contains(chosen)) {
                chosen = metrics.isEmpty() ? "Vehicle speed" : metrics.get(0);
                activeTripMetric = chosen;
            }

            LinearLayout mapCard = new LinearLayout(this);
            mapCard.setOrientation(LinearLayout.VERTICAL);
            mapCard.setPadding(dp(12), dp(12), dp(12), dp(12));
            mapCard.setBackground(theme.borderedPanel(theme.surface, theme.border, dp(14), dp(1)));
            LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(-1, -2);
            mlp.topMargin = dp(8);
            mapCard.setLayoutParams(mlp);

            LinearLayout mapHeader = new LinearLayout(this);
            mapHeader.setOrientation(LinearLayout.HORIZONTAL);
            mapHeader.setGravity(Gravity.CENTER_VERTICAL);

            TextView mt = new TextView(this);
            mt.setText("GPS Route Heatmap · " + chosen);
            mt.setTextSize(13);
            mt.setTypeface(Typeface.DEFAULT_BOLD);
            mt.setTextColor(theme.textPrimary);
            mapHeader.addView(mt, new LinearLayout.LayoutParams(0, -2, 1f));

            Button roadMapBtn = makeOutlinedButton(
                    tripRoadMapEnabled ? "Road map: On (OSM)" : "Road map: Off",
                    tripRoadMapEnabled ? theme.accent : theme.surfaceMuted,
                    tripRoadMapEnabled ? theme.accent : theme.border,
                    tripRoadMapEnabled ? theme.accentText : theme.textPrimary,
                    v -> {
                        tripRoadMapEnabled = !tripRoadMapEnabled;
                        OsmTileCache.setRoadMapEnabled(tripRoadMapEnabled);
                        if (prefs != null) {
                            prefs.edit().putBoolean(PREF_TRIP_ROAD_MAP, tripRoadMapEnabled).apply();
                        }
                        renderReportView();
                    });
            roadMapBtn.setTextSize(11);
            roadMapBtn.setMinHeight(dp(30));
            roadMapBtn.setPadding(dp(10), dp(4), dp(10), dp(4));
            mapHeader.addView(roadMapBtn, new LinearLayout.LayoutParams(-2, -2));
            mapCard.addView(mapHeader, new LinearLayout.LayoutParams(-1, -2));

            if (!metrics.isEmpty()) {
                HorizontalScrollView hsv = new HorizontalScrollView(this);
                hsv.setHorizontalScrollBarEnabled(false);
                LinearLayout pillRow = new LinearLayout(this);
                pillRow.setOrientation(LinearLayout.HORIZONTAL);
                int maxPills = Math.min(metrics.size(), 10);
                for (int i = 0; i < maxPills; i++) {
                    final String metricName = metrics.get(i);
                    boolean sel = metricName.equals(chosen);
                    Button pill = makeOutlinedButton(metricName,
                            sel ? theme.accent : theme.surfaceMuted,
                            sel ? theme.accent : theme.border,
                            sel ? theme.accentText : theme.textPrimary,
                            v -> {
                                activeTripMetric = metricName;
                                renderReportView();
                            });
                    pill.setTextSize(11);
                    pill.setMinHeight(dp(32));
                    pill.setPadding(dp(10), dp(4), dp(10), dp(4));
                    LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(-2, -2);
                    if (i > 0) plp.leftMargin = dp(6);
                    pillRow.addView(pill, plp);
                }
                hsv.addView(pillRow);
                LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(-1, -2);
                hlp.topMargin = dp(8);
                mapCard.addView(hsv, hlp);
            }

            if (activeMapViewState != null && !trip.tripId.equals(activeMapViewState.tripId)) {
                activeMapViewState = null;
            }
            TripMapView mapView = new TripMapView(this);
            mapView.setData(trip, chosen, theme.dark, tripRoadMapEnabled);
            if (activeMapViewState != null) {
                mapView.restoreState(activeMapViewState);
            }
            mapView.setStateListener(st -> activeMapViewState = st);
            LinearLayout.LayoutParams mvLp = new LinearLayout.LayoutParams(-1, dp(260));
            mvLp.topMargin = dp(8);
            mapCard.addView(mapView, mvLp);

            TextView mapHint = new TextView(this);
            mapHint.setText(tripRoadMapEnabled
                    ? "OpenStreetMap road tiles enabled for this and future trips (sends route-area requests to tile.openstreetmap.org; cached locally). Tap Road map: On to cancel pending downloads and return to 100% offline vector."
                    : "Offline vector map (zero external requests). Tap Road map: Off to enable OpenStreetMap streets for this and future trips (sends route-area tile requests to tile.openstreetmap.org).");
            mapHint.setTextSize(11);
            mapHint.setTextColor(theme.textSecondary);
            mapHint.setPadding(0, dp(6), 0, 0);
            mapCard.addView(mapHint);

            if (tripRoadMapEnabled) {
                TextView osmLink = new TextView(this);
                osmLink.setText("Map data © OpenStreetMap contributors (ODbL) · https://www.openstreetmap.org/copyright");
                osmLink.setTextSize(11);
                osmLink.setTextColor(theme.accent);
                osmLink.setPaintFlags(osmLink.getPaintFlags() | Paint.UNDERLINE_TEXT_FLAG);
                osmLink.setPadding(0, dp(4), 0, 0);
                osmLink.setOnClickListener(v -> {
                    try {
                        startActivity(new Intent(Intent.ACTION_VIEW,
                                Uri.parse("https://www.openstreetmap.org/copyright")));
                    } catch (ActivityNotFoundException ignored) {
                        setStatusText("Open https://www.openstreetmap.org/copyright in a browser for OpenStreetMap license details.");
                    }
                });
                mapCard.addView(osmLink);
            }

            diagPanel.addView(mapCard);
        }

        // Trip Analytics Card
        LinearLayout kpiCard = new LinearLayout(this);
        kpiCard.setOrientation(LinearLayout.VERTICAL);
        kpiCard.setPadding(dp(14), dp(12), dp(14), dp(12));
        kpiCard.setBackground(theme.borderedPanel(theme.surface, theme.border, dp(14), dp(1)));
        LinearLayout.LayoutParams klp = new LinearLayout.LayoutParams(-1, -2);
        klp.topMargin = dp(8);
        kpiCard.setLayoutParams(klp);

        TextView kt = new TextView(this);
        kt.setText("Trip Analytics & Driving Breakdown");
        kt.setTextSize(13);
        kt.setTypeface(Typeface.DEFAULT_BOLD);
        kt.setTextColor(theme.textPrimary);
        kpiCard.addView(kt);

        addKeyValueRow(kpiCard, "Duration", TripRecorder.formatDuration(trip.durationMs)
                + " (" + TripRecorder.formatDuration(trip.movingTimeMs) + " moving · "
                + TripRecorder.formatDuration(trip.idleTimeMs) + " idle)", false);
        addKeyValueRow(kpiCard, "Distance", String.format(Locale.ROOT, "%.2f km", trip.distanceKm)
                + (trip.gpsDistanceKm > 0.01 && trip.obdDistanceKm > 0.01
                ? String.format(Locale.ROOT, " (GPS %.2f · OBD %.2f)", trip.gpsDistanceKm, trip.obdDistanceKm) : ""), false);
        addKeyValueRow(kpiCard, "Speed (Avg / Moving / Max)",
                String.format(Locale.ROOT, "%.1f / %.1f / %.0f km/h",
                        trip.avgSpeedKmh, trip.avgMovingSpeedKmh, trip.maxSpeedKmh), false);
        if (trip.hasSpeedoOffset) {
            addKeyValueRow(kpiCard, "Speedo vs GPS",
                    String.format(Locale.ROOT, "%+.1f%% (OBD vs GPS >=25 km/h)", trip.speedoOffsetPct), false);
        }
        if (trip.hasAltitude) {
            addKeyValueRow(kpiCard, "Elevation",
                    String.format(Locale.ROOT, "+%.0f m / -%.0f m (%.0f to %.0f m)",
                            trip.elevationGainM, trip.elevationLossM, trip.minAltitudeM, trip.maxAltitudeM), false);
        }
        if (trip.estimatedFuelLiters > 0.01) {
            String fTxt = String.format(Locale.ROOT, "%.2f L", trip.estimatedFuelLiters);
            if (trip.avgFuelL100Km > 0.1) fTxt += String.format(Locale.ROOT, " (%.1f L/100 km)", trip.avgFuelL100Km);
            if (!trip.fuelSource.isEmpty()) fTxt += " · " + trip.fuelSource;
            addKeyValueRow(kpiCard, "Fuel estimate", fTxt, false);
        }
        if (!trip.startMilSummary.isEmpty()) {
            String mil = trip.startMilSummary;
            if (!trip.endMilSummary.isEmpty() && !trip.endMilSummary.equals(trip.startMilSummary)) {
                mil += " → " + trip.endMilSummary;
            }
            addKeyValueRow(kpiCard, "MIL / Monitors", mil, false);
        }
        long szTot = trip.speedZoneMs[0] + trip.speedZoneMs[1] + trip.speedZoneMs[2] + trip.speedZoneMs[3];
        if (szTot > 0L) {
            addKeyValueRow(kpiCard, "Speed zones",
                    String.format(Locale.ROOT, "Idle %.0f%% · City %.0f%% · Rural %.0f%% · Hwy %.0f%%",
                            trip.speedZoneMs[0] * 100.0 / szTot,
                            trip.speedZoneMs[1] * 100.0 / szTot,
                            trip.speedZoneMs[2] * 100.0 / szTot,
                            trip.speedZoneMs[3] * 100.0 / szTot), false);
        }
        long rpmTot = trip.rpmBandMs[0] + trip.rpmBandMs[1] + trip.rpmBandMs[2] + trip.rpmBandMs[3];
        if (rpmTot > 0L) {
            addKeyValueRow(kpiCard, "RPM bands",
                    String.format(Locale.ROOT, "<1k %.0f%% · 1-2k %.0f%% · 2-3k %.0f%% · 3k+ %.0f%%",
                            trip.rpmBandMs[0] * 100.0 / rpmTot,
                            trip.rpmBandMs[1] * 100.0 / rpmTot,
                            trip.rpmBandMs[2] * 100.0 / rpmTot,
                            trip.rpmBandMs[3] * 100.0 / rpmTot), false);
        }
        String boostRangeNote = trip.boostMeasurementNote();
        if (!boostRangeNote.isEmpty()) {
            addKeyValueRow(kpiCard, "Boost range note", boostRangeNote, false);
        }
        diagPanel.addView(kpiCard);

        // Alert Events Card (#133: prioritize CRITICAL events and disclose observed vs displayed/omitted counts)
        if (!trip.alertEvents.isEmpty()) {
            LinearLayout alertCard = new LinearLayout(this);
            alertCard.setOrientation(LinearLayout.VERTICAL);
            alertCard.setPadding(dp(14), dp(12), dp(14), dp(12));
            alertCard.setBackground(theme.borderedPanel(theme.amberBg, theme.amberText, dp(14), dp(1)));
            LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(-1, -2);
            alp.topMargin = dp(8);
            alertCard.setLayoutParams(alp);

            List<TripRecorder.AlertEvent> shownAlerts = trip.prioritizedAlerts(25);
            int critCount = trip.criticalAlertCount();
            int omitted = Math.max(0, trip.totalObservedAlerts - shownAlerts.size());
            StringBuilder hdr = new StringBuilder("Sensor Alerts (").append(trip.totalObservedAlerts).append(" observed");
            if (critCount > 0) hdr.append(", ").append(critCount).append(" critical");
            if (omitted > 0) hdr.append(" · showing ").append(shownAlerts.size()).append(", ").append(omitted).append(" omitted");
            hdr.append(")");

            TextView at = new TextView(this);
            at.setText(hdr.toString());
            at.setTextSize(13);
            at.setTypeface(Typeface.DEFAULT_BOLD);
            at.setTextColor(theme.amberText);
            alertCard.addView(at);

            for (TripRecorder.AlertEvent ae : shownAlerts) {
                addKeyValueRow(alertCard,
                        TripRecorder.formatDuration(ae.elapsedMs) + " · " + ae.sensor,
                        ae.level.name() + " · " + ae.value + " — " + ae.message, false);
            }
            diagPanel.addView(alertCard);
        }

        // All Recorded Channels Card
        if (!trip.channels.isEmpty()) {
            LinearLayout chCard = new LinearLayout(this);
            chCard.setOrientation(LinearLayout.VERTICAL);
            chCard.setPadding(dp(14), dp(12), dp(14), dp(12));
            chCard.setBackground(theme.borderedPanel(theme.surface, theme.border, dp(14), dp(1)));
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-1, -2);
            clp.topMargin = dp(8);
            chCard.setLayoutParams(clp);

            TextView ct = new TextView(this);
            ct.setText("All Recorded Channels (" + trip.channels.size() + ") — Min / Avg / Max");
            ct.setTextSize(13);
            ct.setTypeface(Typeface.DEFAULT_BOLD);
            ct.setTextColor(theme.textPrimary);
            chCard.addView(ct);

            for (TripRecorder.ChannelStats cs : trip.channels.values()) {
                if (cs.count == 0) continue;
                addKeyValueRow(chCard, cs.name,
                        cs.formatVal(cs.min) + "  /  " + cs.formatVal(cs.avg()) + "  /  " + cs.formatVal(cs.max),
                        true);
            }
            diagPanel.addView(chCard);
        }
    }

    private void renderAdapterProfileCards(AdapterProfiler.Report r) {
        boolean writeReady = r.writeGrade == AdapterProfiler.Grade.READY;
        boolean diagReady = r.diagGrade == AdapterProfiler.Grade.READY;
        LinearLayout banner = new LinearLayout(this);
        banner.setOrientation(LinearLayout.VERTICAL);
        banner.setPadding(dp(14), dp(12), dp(14), dp(12));
        banner.setBackground(theme.borderedPanel(
                writeReady ? theme.accentSoft : (diagReady ? theme.amberBg : theme.rustBg),
                writeReady ? theme.accent : (diagReady ? theme.amberText : theme.rust), dp(14), dp(1)));

        TextView head = new TextView(this);
        head.setText(r.headline);
        head.setTextSize(15);
        head.setTypeface(Typeface.DEFAULT_BOLD);
        head.setTextColor(writeReady ? theme.accentSoftText : (diagReady ? theme.amberText : theme.rust));
        banner.addView(head);

        TextView sub = new TextView(this);
        sub.setText((r.adapterVersion.isEmpty() ? "Unknown firmware" : r.adapterVersion)
                + (r.voltage.isEmpty() ? "" : " · " + r.voltage)
                + String.format(Locale.ROOT, "\nLatency: min %d ms · avg %d ms · max %d ms",
                r.minLatencyMs, r.avgLatencyMs, r.maxLatencyMs));
        sub.setTextSize(12);
        sub.setTextColor(theme.textSecondary);
        sub.setPadding(0, dp(3), 0, 0);
        banner.addView(sub);
        diagPanel.addView(banner, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout matrix = new LinearLayout(this);
        matrix.setOrientation(LinearLayout.VERTICAL);
        matrix.setPadding(dp(14), dp(12), dp(14), dp(12));
        matrix.setBackground(theme.borderedPanel(theme.surface, theme.border, dp(14), dp(1)));
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(-1, -2);
        mlp.topMargin = dp(8);
        matrix.setLayoutParams(mlp);

        TextView mt = new TextView(this);
        mt.setText("AT Command Capability Matrix (0 CAN frames sent)");
        mt.setTextSize(13);
        mt.setTypeface(Typeface.DEFAULT_BOLD);
        mt.setTextColor(theme.textPrimary);
        matrix.addView(mt);

        for (AdapterProfiler.ProbeStep s : r.steps) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
            rlp.topMargin = dp(6);
            row.setLayoutParams(rlp);

            TextView cmd = new TextView(this);
            cmd.setText(s.command + " · " + s.purpose);
            cmd.setTextSize(12);
            cmd.setTextColor(theme.textPrimary);
            row.addView(cmd, new LinearLayout.LayoutParams(0, -2, 1f));

            TextView pill = new TextView(this);
            pill.setText((s.ok ? "OK" : "FAIL") + " " + s.latencyMs + "ms");
            pill.setTextSize(11);
            pill.setTypeface(Typeface.DEFAULT_BOLD);
            pill.setTextColor(s.ok ? theme.accentSoftText : theme.rust);
            pill.setPadding(dp(8), dp(2), dp(8), dp(2));
            pill.setBackground(theme.panel(s.ok ? theme.accentSoft : theme.rustBg, dp(8)));
            row.addView(pill, new LinearLayout.LayoutParams(-2, -2));
            matrix.addView(row);
        }
        diagPanel.addView(matrix);
    }

    private void renderInspectionCards(InspectionReport.Report r) {
        boolean warn = r.partial || (r.health != null && r.health.totalDtcs > 0);
        LinearLayout banner = new LinearLayout(this);
        banner.setOrientation(LinearLayout.VERTICAL);
        banner.setPadding(dp(14), dp(12), dp(14), dp(12));
        banner.setBackground(theme.borderedPanel(
                warn ? theme.amberBg : theme.accentSoft,
                warn ? theme.amberText : theme.accent, dp(14), dp(1)));

        TextView head = new TextView(this);
        head.setText("Vehicle Inspection · " + r.profileKey);
        head.setTextSize(16);
        head.setTypeface(Typeface.DEFAULT_BOLD);
        head.setTextColor(warn ? theme.amberText : theme.accentSoftText);
        banner.addView(head);

        TextView sub = new TextView(this);
        sub.setText(r.headline + "\n" + shortTime(r.timestamp));
        sub.setTextSize(12);
        sub.setTextColor(theme.textSecondary);
        sub.setPadding(0, dp(3), 0, 0);
        banner.addView(sub);

        if (!isSessionActive()) {
            Button exportBtn = makeButton("Export report (PDF / HTML / Markdown)…",
                    theme.accent, theme.accentText, v -> showReportExportPicker(r));
            exportBtn.setTextSize(13);
            exportBtn.setMinHeight(dp(40));
            LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(-1, -2);
            hlp.topMargin = dp(8);
            banner.addView(exportBtn, hlp);

            if (r.health != null && r.health.modules.size() > 1) {
                Button cmpBtn = makeOutlinedButton("Compare health scan with history…",
                        theme.surface, theme.border, theme.textPrimary,
                        v -> compareCurrentHealthWithHistory(r.health, r.maskedVin, r.vehicleId));
                cmpBtn.setTextSize(12);
                cmpBtn.setMinHeight(dp(36));
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-1, -2);
                clp.topMargin = dp(6);
                banner.addView(cmpBtn, clp);
            }
        }
        diagPanel.addView(banner, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout summaryCard = new LinearLayout(this);
        summaryCard.setOrientation(LinearLayout.VERTICAL);
        summaryCard.setPadding(dp(14), dp(12), dp(14), dp(12));
        summaryCard.setBackground(theme.borderedPanel(theme.surface, theme.border, dp(14), dp(1)));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-1, -2);
        slp.topMargin = dp(8);
        summaryCard.setLayoutParams(slp);
        addKeyValueRow(summaryCard, "1. Mode 09 ECU Info",
                r.vehicleInfo != null ? r.vehicleInfo.headline() : "Not run / unavailable", false);
        addKeyValueRow(summaryCard, "2. Multi-ECU Health Scan",
                r.health != null ? r.health.headline() : "Not run / unavailable", false);
        addKeyValueRow(summaryCard, "3. Emissions Readiness",
                r.readiness != null
                        ? (r.readiness.headline() + " · " + r.readiness.freezeHeadline())
                        : "Not run / unavailable", false);
        addKeyValueRow(summaryCard, "4. Engine Sensor Snapshot",
                r.snapshotSummary(), false);
        if (r.partial && !r.coverageGaps.isEmpty()) {
            StringBuilder gapsSb = new StringBuilder();
            for (int i = 0; i < r.coverageGaps.size(); i++) {
                if (i > 0) gapsSb.append("; ");
                gapsSb.append(r.coverageGaps.get(i));
            }
            addKeyValueRow(summaryCard, "Coverage notes", gapsSb.toString(), false);
        }
        diagPanel.addView(summaryCard);

        if (r.health != null) {
            renderHealthCards(r.health, r.maskedVin, r.vehicleId);
        }
    }

    private void renderReadinessAssistCards(ReadinessAssistant.Report r) {
        boolean ready = r.allReady();
        LinearLayout banner = new LinearLayout(this);
        banner.setOrientation(LinearLayout.VERTICAL);
        banner.setPadding(dp(14), dp(12), dp(14), dp(12));
        banner.setBackground(theme.borderedPanel(
                ready ? theme.accentSoft : theme.amberBg,
                ready ? theme.accent : theme.amberText, dp(14), dp(1)));

        TextView head = new TextView(this);
        head.setText((r.running ? "LIVE ASSIST · " : "STOPPED · ") + r.headline);
        head.setTextSize(15);
        head.setTypeface(Typeface.DEFAULT_BOLD);
        head.setTextColor(ready ? theme.accentSoftText : theme.amberText);
        banner.addView(head);

        StringBuilder subSb = new StringBuilder("Polls: ").append(r.pollCount);
        if (r.warmupsSinceClear >= 0) subSb.append(" · Warm-ups: ").append(r.warmupsSinceClear);
        if (r.distanceSinceClearKm >= 0) subSb.append(" · Since clear: ").append(r.distanceSinceClearKm).append(" km");
        StringBuilder liveLine = new StringBuilder();
        if (r.coolantC != Integer.MIN_VALUE) liveLine.append("Coolant ").append(r.coolantC).append(" °C");
        if (r.speedKmh >= 0) {
            if (liveLine.length() > 0) liveLine.append(" · ");
            liveLine.append(r.speedKmh).append(" km/h");
        }
        if (r.rpm >= 0) {
            if (liveLine.length() > 0) liveLine.append(" · ");
            liveLine.append(String.format(Locale.ROOT, "%.0f rpm", r.rpm));
        }
        if (liveLine.length() > 0) subSb.append('\n').append(liveLine);
        if (!r.running && !r.stopReason.isEmpty()) subSb.append('\n').append(r.stopReason);
        subSb.append('\n').append(r.verdict);
        TextView sub = new TextView(this);
        sub.setText(subSb.toString());
        sub.setTextSize(12);
        sub.setTextColor(theme.textSecondary);
        sub.setPadding(0, dp(3), 0, 0);
        banner.addView(sub);
        diagPanel.addView(banner, new LinearLayout.LayoutParams(-1, -2));

        if (!r.newlyCompleted.isEmpty()) {
            LinearLayout doneCard = new LinearLayout(this);
            doneCard.setOrientation(LinearLayout.VERTICAL);
            doneCard.setPadding(dp(14), dp(10), dp(14), dp(10));
            doneCard.setBackground(theme.borderedPanel(theme.accentSoft, theme.accent, dp(13), dp(1)));
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(-1, -2);
            dlp.topMargin = dp(8);
            doneCard.setLayoutParams(dlp);
            TextView dt = new TextView(this);
            dt.setText("Completed & currently ready this session: " + joinList(r.newlyCompleted, ", "));
            dt.setTextSize(13);
            dt.setTypeface(Typeface.DEFAULT_BOLD);
            dt.setTextColor(theme.accentSoftText);
            doneCard.addView(dt);
            diagPanel.addView(doneCard);
        }

        List<String> regressed = r.regressedCompletions();
        if (!regressed.isEmpty()) {
            LinearLayout regCard = new LinearLayout(this);
            regCard.setOrientation(LinearLayout.VERTICAL);
            regCard.setPadding(dp(14), dp(10), dp(14), dp(10));
            regCard.setBackground(theme.borderedPanel(theme.amberBg, theme.amberText, dp(13), dp(1)));
            LinearLayout.LayoutParams rglp = new LinearLayout.LayoutParams(-1, -2);
            rglp.topMargin = dp(8);
            regCard.setLayoutParams(rglp);
            TextView rt = new TextView(this);
            rt.setText("Completed earlier in session (currently incomplete): " + joinList(regressed, ", "));
            rt.setTextSize(12);
            rt.setTypeface(Typeface.DEFAULT_BOLD);
            rt.setTextColor(theme.amberText);
            regCard.addView(rt);
            diagPanel.addView(regCard);
        }

        if (r.latestReadiness != null && r.latestReadiness.statusAvailable) {
            LinearLayout listCard = new LinearLayout(this);
            listCard.setOrientation(LinearLayout.VERTICAL);
            listCard.setPadding(dp(14), dp(12), dp(14), dp(12));
            listCard.setBackground(theme.borderedPanel(theme.surface, theme.border, dp(14), dp(1)));
            LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(-1, -2);
            llp.topMargin = dp(8);
            listCard.setLayoutParams(llp);

            TextView title = new TextView(this);
            title.setText("Monitors & Drive-Cycle Guidance");
            title.setTextSize(13);
            title.setTypeface(Typeface.DEFAULT_BOLD);
            title.setTextColor(theme.textPrimary);
            listCard.addView(title);

            for (ObdReadiness.Monitor m : r.latestReadiness.monitors) {
                if (!m.available) continue;
                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.VERTICAL);
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
                rlp.topMargin = dp(8);
                row.setLayoutParams(rlp);

                LinearLayout top = new LinearLayout(this);
                top.setOrientation(LinearLayout.HORIZONTAL);
                top.setGravity(Gravity.CENTER_VERTICAL);
                TextView nm = new TextView(this);
                nm.setText(m.name);
                nm.setTextSize(13);
                nm.setTypeface(Typeface.DEFAULT_BOLD);
                nm.setTextColor(theme.textPrimary);
                top.addView(nm, new LinearLayout.LayoutParams(0, -2, 1f));

                TextView st = new TextView(this);
                st.setText(ReadinessAssistant.monitorBadge(m, r));
                st.setTextSize(11);
                st.setTypeface(Typeface.DEFAULT_BOLD);
                st.setTextColor(m.complete ? theme.accentSoftText : theme.amberText);
                st.setPadding(dp(8), dp(2), dp(8), dp(2));
                st.setBackground(theme.panel(m.complete ? theme.accentSoft : theme.amberBg, dp(8)));
                top.addView(st, new LinearLayout.LayoutParams(-2, -2));
                row.addView(top);

                if (!m.complete) {
                    TextView tip = new TextView(this);
                    tip.setText(ReadinessAssistant.driveCycleTip(m.name));
                    tip.setTextSize(12);
                    tip.setTextColor(theme.textSecondary);
                    tip.setPadding(0, dp(2), 0, 0);
                    row.addView(tip);
                }
                listCard.addView(row);
            }
            diagPanel.addView(listCard);
        }
    }

    private void renderTelemetryCards(VehicleCheck.TelemetryFrame frame) {
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.VERTICAL);
        header.setPadding(dp(14), dp(12), dp(14), dp(12));
        header.setBackground(theme.borderedPanel(
                frame.voltageWarn ? theme.amberBg : theme.accentSoft,
                frame.voltageWarn ? theme.rust : theme.accent, dp(14), dp(1)));
        TextView headTitle = new TextView(this);
        String badge = !frame.live ? "SNAPSHOT"
                : (activeLiveLog != null && activeLiveLog.isDieselPreset() ? "LIVE 1.8L DI-DC DIESEL · #" + frame.sampleNumber
                : (activeLiveLog != null && activeLiveLog.isCustomPreset() ? "LIVE CUSTOM · #" + frame.sampleNumber
                : (frame.extended ? "LIVE EXTENDED · #" + frame.sampleNumber : "LIVE CORE · #" + frame.sampleNumber)));
        headTitle.setText(badge + "   " + shortTime(frame.timestamp));
        headTitle.setTextSize(13);
        headTitle.setTypeface(Typeface.DEFAULT_BOLD);
        headTitle.setTextColor(frame.voltageWarn ? theme.rust : theme.accentSoftText);
        header.addView(headTitle);
        if (frame.live && activeLiveLog != null && activeLiveLog.totalFrameCount() > 0) {
            TextView rec = new TextView(this);
            int total = activeLiveLog.totalFrameCount();
            int retained = activeLiveLog.rowCount();
            double hz = activeLiveLog.sampleRateHz();
            String rateStr = hz > 0.0 ? String.format(Locale.ROOT, " · %.2f Hz", hz) : "";
            String countStr = activeLiveLog.isCapped()
                    ? (total + " samples (CSV retains latest " + retained + ")")
                    : (total + (total == 1 ? " sample" : " samples"));
            rec.setText((isSessionActive() ? "Recording CSV · " : "Session complete · ")
                    + countStr + rateStr + " (Min / Avg / Max & sparklines)");
            rec.setTextSize(12);
            rec.setTextColor(theme.textSecondary);
            rec.setPadding(0, dp(2), 0, 0);
            header.addView(rec);
        }
        if (frame.voltageWarn) {
            TextView warnTxt = new TextView(this);
            warnTxt.setText("Voltage outside 12–15 V. Verify with a meter.");
            warnTxt.setTextSize(13);
            warnTxt.setTextColor(theme.rust);
            warnTxt.setPadding(0, dp(3), 0, 0);
            header.addView(warnTxt);
        }
        diagPanel.addView(header, new LinearLayout.LayoutParams(-1, -2));

        if (!isSessionActive() && frame.live && activeLiveLog != null && activeLiveLog.rowCount() >= 2) {
            LinearLayout sumCard = new LinearLayout(this);
            sumCard.setOrientation(LinearLayout.VERTICAL);
            sumCard.setPadding(dp(14), dp(10), dp(14), dp(10));
            sumCard.setBackground(theme.borderedPanel(theme.surface, theme.border, dp(13), dp(1)));
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-1, -2);
            slp.topMargin = dp(8);
            sumCard.setLayoutParams(slp);
            TextView st = new TextView(this);
            st.setText(activeLiveLog.formatSessionSummary());
            st.setTextSize(12);
            st.setTextColor(theme.textPrimary);
            sumCard.addView(st);
            diagPanel.addView(sumCard);
        }

        List<VehicleCheck.TelemetryItem> items = frame.items;
        for (int i = 0; i < items.size(); i += 2) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(-1, -2);
            rowLp.topMargin = dp(8);

            View left = buildTelemetryCard(items.get(i), frame.live);
            LinearLayout.LayoutParams leftLp = new LinearLayout.LayoutParams(0, -1, 1f);
            row.addView(left, leftLp);

            if (i + 1 < items.size()) {
                View right = buildTelemetryCard(items.get(i + 1), frame.live);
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

    private View buildTelemetryCard(VehicleCheck.TelemetryItem item, boolean showPeaks) {
        SensorAlerts.Alert alert = SensorAlerts.evaluate(item.label, item.value);
        boolean isCrit = alert.level == SensorAlerts.Level.CRITICAL;
        boolean isWarn = item.warn || alert.level == SensorAlerts.Level.WARN;
        boolean isInfo = alert.level == SensorAlerts.Level.INFO;
        int bg = isCrit ? theme.rustBg : (isWarn ? theme.amberBg : (isInfo ? theme.accentSoft : theme.surface));
        int stroke = isCrit ? theme.rust : (isWarn ? theme.amberText : (isInfo ? theme.accent : theme.border));

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(12), dp(10), dp(12), dp(10));
        card.setBackground(theme.borderedPanel(bg, stroke, dp(13), dp(1)));

        TextView lbl = new TextView(this);
        lbl.setText(item.label.toUpperCase(Locale.ROOT));
        lbl.setTextSize(11);
        lbl.setTypeface(Typeface.DEFAULT_BOLD);
        lbl.setTextColor(isCrit ? theme.rust : (isWarn ? theme.amberText : theme.textSecondary));
        card.addView(lbl);

        TextView val = new TextView(this);
        val.setText(item.value);
        val.setTextSize(item.value.length() > 22 ? 14 : 18);
        val.setTypeface(Typeface.DEFAULT_BOLD);
        val.setTextColor(isCrit ? theme.rust : theme.textPrimary);
        val.setPadding(0, dp(4), 0, 0);
        card.addView(val);

        if (alert.isActive()) {
            TextView alView = new TextView(this);
            alView.setText(alert.message);
            alView.setTextSize(11);
            alView.setTypeface(Typeface.DEFAULT_BOLD);
            alView.setTextColor(isCrit ? theme.rust : (isWarn ? theme.amberText : theme.accentSoftText));
            alView.setPadding(0, dp(2), 0, 0);
            card.addView(alView);
        }

        if (showPeaks && activeLiveLog != null) {
            List<Double> pts = activeLiveLog.seriesFor(item.label);
            if (pts.size() >= 2) {
                SparklineView spark = new SparklineView(this, pts,
                        (isCrit || isWarn) ? theme.rust : theme.accent, theme.border);
                LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-1, dp(28));
                slp.topMargin = dp(4);
                card.addView(spark, slp);
            }
            LiveSessionLog.Peak peak = activeLiveLog.peakFor(item.label);
            if (peak != null && peak.count >= 2) {
                TextView pk = new TextView(this);
                pk.setText(peak.detailedSummary());
                pk.setTextSize(10);
                pk.setTextColor(theme.textSecondary);
                pk.setPadding(0, dp(3), 0, 0);
                card.addView(pk);
            }
        }
        return card;
    }

    private void renderReadinessCards(ObdReadiness.Report r) {
        boolean warn = !r.statusAvailable || r.milOn || r.incompleteCount > 0;
        LinearLayout banner = new LinearLayout(this);
        banner.setOrientation(LinearLayout.VERTICAL);
        banner.setPadding(dp(14), dp(12), dp(14), dp(12));
        banner.setBackground(theme.borderedPanel(
                r.milOn ? theme.rustBg : (warn ? theme.amberBg : theme.accentSoft),
                r.milOn ? theme.rust : (warn ? theme.amberText : theme.accent), dp(14), dp(1)));

        TextView head = new TextView(this);
        head.setText(r.headline());
        head.setTextSize(16);
        head.setTypeface(Typeface.DEFAULT_BOLD);
        head.setTextColor(r.milOn ? theme.rust : (warn ? theme.amberText : theme.accentSoftText));
        banner.addView(head);

        TextView sub = new TextView(this);
        if (r.statusAvailable) {
            sub.setText((r.compression ? "Compression ignition (Diesel)" : "Spark ignition (Petrol)")
                    + " · ECU " + r.source + " · Confirmed DTCs: " + r.dtcCount);
        } else {
            sub.setText("ECU " + r.source + " · Ignition type, MIL, and DTC count unknown (Mode 01 PID 01 unavailable)");
        }
        sub.setTextSize(12);
        sub.setTextColor(theme.textSecondary);
        sub.setPadding(0, dp(3), 0, 0);
        banner.addView(sub);
        diagPanel.addView(banner, new LinearLayout.LayoutParams(-1, -2));

        // Emissions monitors card
        LinearLayout monCard = new LinearLayout(this);
        monCard.setOrientation(LinearLayout.VERTICAL);
        monCard.setPadding(dp(14), dp(12), dp(14), dp(12));
        monCard.setBackground(theme.borderedPanel(theme.surface, theme.border, dp(14), dp(1)));
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(-1, -2);
        mlp.topMargin = dp(8);
        monCard.setLayoutParams(mlp);

        TextView mTitle = new TextView(this);
        mTitle.setText("Emissions Readiness Monitors (Mode 01 01)");
        mTitle.setTextSize(14);
        mTitle.setTypeface(Typeface.DEFAULT_BOLD);
        mTitle.setTextColor(theme.textPrimary);
        monCard.addView(mTitle);

        int shown = 0;
        for (ObdReadiness.Monitor m : r.monitors) {
            if (!m.available) continue;
            shown++;
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
            rlp.topMargin = dp(7);
            row.setLayoutParams(rlp);

            TextView name = new TextView(this);
            name.setText(m.name + (m.continuous ? " (cont.)" : ""));
            name.setTextSize(13);
            name.setTextColor(theme.textPrimary);
            row.addView(name, new LinearLayout.LayoutParams(0, -2, 1f));

            TextView pill = new TextView(this);
            pill.setText(m.complete ? "READY" : "INCOMPLETE");
            pill.setTextSize(11);
            pill.setTypeface(Typeface.DEFAULT_BOLD);
            pill.setTextColor(m.complete ? theme.accentSoftText : theme.amberText);
            pill.setPadding(dp(9), dp(3), dp(9), dp(3));
            pill.setBackground(theme.panel(m.complete ? theme.accentSoft : theme.amberBg, dp(9)));
            row.addView(pill, new LinearLayout.LayoutParams(-2, -2));
            monCard.addView(row);
        }
        if (shown == 0) {
            TextView none = new TextView(this);
            none.setText(r.statusAvailable
                    ? "No supported readiness monitors reported by ECU."
                    : "Readiness monitor data unavailable (PID 01 not returned).");
            none.setTextSize(13);
            none.setTextColor(theme.textSecondary);
            none.setPadding(0, dp(6), 0, 0);
            monCard.addView(none);
        }
        diagPanel.addView(monCard);

        // Freeze Frame card (Mode 02) — distinguish NONE_STORED vs UNAVAILABLE / DECLINED / INVALID (#30)
        boolean hasFreeze = r.freezeState == ObdReadiness.FreezeFrameState.PRESENT && !r.freezeDtc.isEmpty();
        boolean freezeErr = r.freezeState == ObdReadiness.FreezeFrameState.DECLINED
                || r.freezeState == ObdReadiness.FreezeFrameState.INVALID;
        LinearLayout ffCard = new LinearLayout(this);
        ffCard.setOrientation(LinearLayout.VERTICAL);
        ffCard.setPadding(dp(14), dp(12), dp(14), dp(12));
        ffCard.setBackground(theme.borderedPanel(
                hasFreeze ? theme.amberBg : theme.surface,
                (hasFreeze || freezeErr) ? theme.amberText : theme.border, dp(14), dp(1)));
        LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(-1, -2);
        flp.topMargin = dp(8);
        ffCard.setLayoutParams(flp);

        TextView ffTitle = new TextView(this);
        ffTitle.setText("Freeze Frame Snapshot (Mode 02 · Frame 00)");
        ffTitle.setTextSize(14);
        ffTitle.setTypeface(Typeface.DEFAULT_BOLD);
        ffTitle.setTextColor(theme.textPrimary);
        ffCard.addView(ffTitle);

        if (!hasFreeze) {
            TextView ffEmpty = new TextView(this);
            ffEmpty.setText(r.freezeState == ObdReadiness.FreezeFrameState.NONE_STORED
                    ? "No freeze frame stored — ECU confirmed zero trigger DTC (0000)."
                    : (r.freezeDetail.isEmpty() ? "Freeze frame status unavailable." : r.freezeDetail));
            ffEmpty.setTextSize(13);
            ffEmpty.setTextColor(freezeErr ? theme.amberText : theme.textSecondary);
            ffEmpty.setPadding(0, dp(4), 0, 0);
            ffCard.addView(ffEmpty);
            diagPanel.addView(ffCard);
        } else {
            TextView ffCode = new TextView(this);
            ffCode.setText(r.freezeDtc + "  —  " + r.freezeDtcDesc);
            ffCode.setTextSize(13);
            ffCode.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
            ffCode.setTextColor(theme.amberText);
            ffCode.setPadding(0, dp(4), 0, 0);
            ffCard.addView(ffCode);
            diagPanel.addView(ffCard);

            for (int i = 0; i < r.freezeItems.size(); i += 2) {
                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
                rlp.topMargin = dp(8);
                row.addView(buildTelemetryCard(r.freezeItems.get(i), false), new LinearLayout.LayoutParams(0, -1, 1f));
                if (i + 1 < r.freezeItems.size()) {
                    LinearLayout.LayoutParams rightLp = new LinearLayout.LayoutParams(0, -1, 1f);
                    rightLp.leftMargin = dp(8);
                    row.addView(buildTelemetryCard(r.freezeItems.get(i + 1), false), rightLp);
                } else {
                    LinearLayout.LayoutParams spLp = new LinearLayout.LayoutParams(0, 1, 1f);
                    spLp.leftMargin = dp(8);
                    row.addView(new View(this), spLp);
                }
                diagPanel.addView(row, rlp);
            }
        }
    }

    private void showPresetPicker() {
        if (!editor.canEditOffline() || activeTab == TAB_SUMMARY) return;
        EtacsCatalog.Bank bank = activeTab == TAB_CUSTOM ? EtacsCatalog.Bank.CUSTOM : EtacsCatalog.Bank.VARIANT;
        List<EtacsPresets.Preset> presets = EtacsPresets.forBank(bank);
        if (presets.isEmpty()) return;

        String[] titles = new String[presets.size()];
        for (int i = 0; i < presets.size(); i++) {
            titles[i] = presets.get(i).title;
        }
        dialog()
                .setTitle(bank == EtacsCatalog.Bank.CUSTOM ? "Custom coding presets" : "Variant coding presets")
                .setItems(titles, (d, which) -> confirmApplyPreset(presets.get(which)))
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void confirmApplyPreset(EtacsPresets.Preset preset) {
        if (!editor.canEditOffline()) return;
        String note = preset.bank == EtacsCatalog.Bank.VARIANT
                ? "\n\nNote: This stages Variant changes in the editor (writing Variant later requires .kon + .cuf backups and reboots ETACS)."
                : "\n\nNote: Stages Custom changes in the editor only — nothing is written until you review the diff and tap Write.";
        dialog()
                .setTitle(preset.title)
                .setMessage(preset.description + "\n\nSettings included:\n" + preset.previewSteps() + note)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Stage preset", (d, w) -> {
                    byte[] target = preset.bank == EtacsCatalog.Bank.CUSTOM ? editor.stagedCustom : editor.stagedVariant;
                    EtacsPresets.ApplyResult res = EtacsPresets.apply(preset, target);
                    renderReportView();
                    Toast.makeText(this, res.summary(), Toast.LENGTH_LONG).show();
                })
                .show();
    }

    private void openBackupLibrary() {
        if (isSessionActive() || !canPresentDialog()) return;
        final int scanToken = ++libraryScanToken;
        final Context appCtx = getApplicationContext();
        setStatusText("Scanning saved ETACS backups…");
        new Thread(() -> {
            List<BackupLibrary.Entry> entries = collectBackupLibrary(appCtx);
            ui.post(() -> {
                // Drop superseded callbacks, stopped/destroyed activities, or overlapping sessions (#38).
                if (scanToken != libraryScanToken || !canPresentDialog() || isSessionActive()) return;
                showBackupLibraryDialog(entries, scanToken);
            });
        }, "backup-library").start();
    }

    private List<BackupLibrary.Entry> collectBackupLibrary(Context appCtx) {
        List<BackupLibrary.Entry> all = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (BackupLibrary.Entry e : BackupLibrary.scanDirectories(
                appCtx.getExternalFilesDir("backups"), new File(appCtx.getFilesDir(), "backups"))) {
            if (seen.add(BackupLibrary.dedupeKey(e))) all.add(e);
        }
        if (Build.VERSION.SDK_INT >= 29) {
            ContentResolver cr = appCtx.getContentResolver();
            String[] cols = {
                    MediaStore.MediaColumns._ID,
                    MediaStore.MediaColumns.DISPLAY_NAME,
                    MediaStore.MediaColumns.DATE_MODIFIED
            };
            String sel = MediaStore.MediaColumns.RELATIVE_PATH + " LIKE ?";
            String[] args = {"%DiamondController%"};
            try (Cursor c = cr.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cols, sel, args,
                    MediaStore.MediaColumns.DATE_MODIFIED + " DESC")) {
                if (c != null) {
                    while (c.moveToNext()) {
                        long id = c.getLong(0);
                        String name = c.getString(1);
                        long modSec = c.getLong(2);
                        if (name == null) continue;
                        String lower = name.toLowerCase(Locale.ROOT);
                        if (!lower.endsWith(".kon") && !lower.endsWith(".cuf")) continue;
                        Uri uri = ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, id);
                        try {
                            byte[] raw = readAllBytes(appCtx, uri, 65536);
                            BackupLibrary.Entry e = BackupLibrary.parse(
                                    name, "Downloads/DiamondController/" + name, modSec * 1000L, raw);
                            if (e != null && seen.add(BackupLibrary.dedupeKey(e))) all.add(e);
                        } catch (IOException | RuntimeException ignored) {}
                    }
                }
            } catch (RuntimeException ignored) {}
        }
        BackupLibrary.sortNewestFirst(all);
        return all;
    }

    private void showBackupLibraryDialog(List<BackupLibrary.Entry> entries, int scanToken) {
        if (scanToken != libraryScanToken || !canPresentDialog() || isSessionActive()) return;
        if (entries.isEmpty()) {
            setStatusText("No saved .kon or .cuf backups in library yet.");
            dialog()
                    .setTitle("Backup library")
                    .setMessage("No indexed .kon or .cuf backups found yet.\n\nRead ETACS and save your Variant (.kon) and Custom (.cuf) backups (or automatic pre-write backups will appear here automatically).")
                    .setPositiveButton("Open file manually", (d, w) -> {
                        if (canPresentDialog() && !isSessionActive()) openDocument(REQ_LOAD_FILE);
                    })
                    .setNegativeButton("Close", null)
                    .show();
            return;
        }
        setStatusText("Found " + entries.size() + (entries.size() == 1 ? " saved backup." : " saved backups."));
        String[] labels = new String[entries.size()];
        for (int i = 0; i < entries.size(); i++) {
            BackupLibrary.Entry e = entries.get(i);
            labels[i] = e.displayTitle() + "\n" + e.displaySubtitle();
        }
        dialog()
                .setTitle("Backup library (" + entries.size() + ")")
                .setItems(labels, (d, which) -> showBackupEntryActions(entries, entries.get(which), scanToken))
                .setNegativeButton("Close", null)
                .show();
    }

    private void showBackupEntryActions(List<BackupLibrary.Entry> all, BackupLibrary.Entry entry, int scanToken) {
        if (scanToken != libraryScanToken || !canPresentDialog() || isSessionActive()) return;
        Etacs.Capture cur = editor.activeCapture;
        List<BackupLibrary.Entry> otherBackups = new ArrayList<>();
        if (entry.valid && all != null) {
            for (BackupLibrary.Entry other : all) {
                if (other != entry && other.valid && other.bank == entry.bank) {
                    otherBackups.add(other);
                }
            }
        }
        List<String> options = new ArrayList<>();
        options.add("Inspect / edit offline");
        boolean canDiff = cur != null && ((entry.bank == EtacsCatalog.Bank.VARIANT && cur.hasVariant())
                || (entry.bank == EtacsCatalog.Bank.CUSTOM && cur.hasCustom()));
        if (canDiff) options.add("Compare with current capture");
        if (!otherBackups.isEmpty()) options.add("Compare with another backup…");
        boolean canRestore = entry.valid && btReady && !entry.part.isEmpty() && EtacsCatalog.supportsPart(entry.part);
        if (canRestore) options.add("Restore to car");

        dialog()
                .setTitle(entry.displayTitle())
                .setItems(options.toArray(new String[0]), (d, which) -> {
                    if (scanToken != libraryScanToken || !canPresentDialog() || isSessionActive()) return;
                    String choice = options.get(which);
                    if (choice.startsWith("Inspect")) {
                        Etacs.Capture loaded = entry.toCapture();
                        started = VehicleCheck.timestamp();
                        reportStatus = loaded.integrityValid ? "Loaded from Backup Library." : "Loaded damaged backup (inspection only).";
                        clearDiagnosticResults();
                        loadCaptureIntoEditor(loaded, false, true);
                        summaryText = formatLoadedFileSummary(loaded, entry.fileName);
                        activeTab = loaded.hasCustom() ? TAB_CUSTOM : TAB_VARIANT;
                        filterBox.setText("");
                        modifiedOnlyBox.setChecked(false);
                        setStatusText("Loaded " + entry.fileName + " from library.");
                        renderReportView();
                    } else if (choice.startsWith("Compare with current")) {
                        try {
                            summaryText = compareCaptures(entry.toCapture(), editor.activeCapture, summaryText);
                            activeTab = TAB_SUMMARY;
                            clearDiagnosticResults();
                            showRawLog = true;
                            setStatusText("Compared " + entry.fileName + " against current capture.");
                            renderReportView();
                        } catch (RuntimeException ex) {
                            Toast.makeText(this, ex.getMessage(), Toast.LENGTH_LONG).show();
                        }
                    } else if (choice.startsWith("Compare with another")) {
                        pickBackupComparisonTarget(entry, otherBackups, scanToken);
                    } else if (choice.startsWith("Restore")) {
                        requestWrite(entry.bank, entry.codingBytes, true, entry.part);
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void pickBackupComparisonTarget(BackupLibrary.Entry base, List<BackupLibrary.Entry> others, int scanToken) {
        if (scanToken != libraryScanToken || !canPresentDialog() || isSessionActive()) return;
        String[] labels = new String[others.size()];
        for (int i = 0; i < others.size(); i++) {
            BackupLibrary.Entry o = others.get(i);
            labels[i] = o.displayTitle() + "\n" + o.displaySubtitle();
        }
        dialog()
                .setTitle("Compare " + base.fileName + " against…")
                .setItems(labels, (d, which) -> {
                    if (scanToken != libraryScanToken || !canPresentDialog() || isSessionActive()) return;
                    BackupLibrary.Entry other = others.get(which);
                    try {
                        String diff = BackupDiff.formatBackupComparison(base, other);
                        clearDiagnosticResults();
                        started = VehicleCheck.timestamp();
                        reportStatus = "Direct backup-to-backup comparison.";
                        summaryText = diff;
                        activeStandaloneComparison = diff;
                        activeTab = TAB_SUMMARY;
                        showRawLog = true;
                        setStatusText("Compared " + base.fileName + " vs " + other.fileName + ".");
                        renderReportView();
                    } catch (RuntimeException ex) {
                        Toast.makeText(this, ex.getMessage(), Toast.LENGTH_LONG).show();
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void exportLiveCsv() {
        if (activeLiveLog == null || activeLiveLog.rowCount() == 0) return;
        byte[] csvBytes = activeLiveLog.toCsvBytes();
        pendingBytes = csvBytes;
        RetainedDiagnostics.writePendingCsv(getCacheDir(), csvBytes, REQ_SAVE_CSV);
        pendingExportOriginal = false;
        pendingExportReq = REQ_SAVE_CSV;
        String date = new java.text.SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date());
        pendingExportFileName = activeLiveLog.suggestedFileName(date);
        createDocument(REQ_SAVE_CSV, "text/csv", pendingExportFileName);
    }

    private void renderHealthCards(MultiEcuScan.Report health) {
        renderHealthCards(health, "", "");
    }

    private void renderHealthCards(MultiEcuScan.Report health, String maskedVin, String vehicleId) {
        boolean hasFaults = health.totalDtcs > 0;
        boolean warn = hasFaults || health.incomplete;
        LinearLayout banner = new LinearLayout(this);
        banner.setOrientation(LinearLayout.VERTICAL);
        banner.setPadding(dp(14), dp(12), dp(14), dp(12));
        banner.setBackground(theme.borderedPanel(
                warn ? theme.amberBg : theme.accentSoft,
                warn ? theme.amberText : theme.accent, dp(14), dp(1)));

        TextView headline = new TextView(this);
        headline.setText(health.headline());
        headline.setTextSize(16);
        headline.setTypeface(Typeface.DEFAULT_BOLD);
        headline.setTextColor(warn ? theme.amberText : theme.accentSoftText);
        banner.addView(headline);

        TextView sub = new TextView(this);
        String subText = "Read-only diagnostic scan · " + shortTime(health.timestamp);
        if (health.incomplete) {
            subText += health.interrupted && !health.interruptedReason.isEmpty()
                    ? "\nIncomplete coverage: " + health.interruptedReason
                    : "\nIncomplete coverage: some modules could not be scanned or returned read errors.";
        }
        if (health.hasCodingDtcs) {
            subText += "\nCodes marked [coding] are commonly triggered by ETACS Variant coding changes.";
        }
        sub.setText(subText);
        sub.setTextSize(13);
        sub.setTextColor(theme.textSecondary);
        sub.setPadding(0, dp(3), 0, 0);
        banner.addView(sub);

        if (!isSessionActive() && activeInspection == null) {
            String btnLabel = health.modules.size() > 1
                    ? "Export health report (PDF / HTML / Markdown)…"
                    : "Export engine codes report (PDF / HTML / Markdown)…";
            Button exportBtn = makeButton(btnLabel,
                    theme.accent, theme.accentText,
                    v -> showReportExportPicker(InspectionReport.Report.forHealthScan(
                            VERSION, health, maskedVin, vehicleId, lastScanAdapterInfo)));
            exportBtn.setTextSize(13);
            exportBtn.setMinHeight(dp(40));
            LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(-1, -2);
            elp.topMargin = dp(8);
            banner.addView(exportBtn, elp);
        }

        if (!isSessionActive() && health.modules.size() > 1) {
            Button cmpHist = makeOutlinedButton("Compare with previous scan…",
                    theme.surface, theme.border, theme.textPrimary,
                    v -> compareCurrentHealthWithHistory(health, maskedVin, vehicleId));
            cmpHist.setTextSize(12);
            cmpHist.setMinHeight(dp(36));
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-1, -2);
            clp.topMargin = dp(activeInspection == null ? 6 : 8);
            banner.addView(cmpHist, clp);
        }
        diagPanel.addView(banner, new LinearLayout.LayoutParams(-1, -2));

        List<String> unscannedNames = new ArrayList<>();
        List<String> absentNames = new ArrayList<>();
        for (MultiEcuScan.ModuleResult mod : health.modules) {
            if (mod.status == MultiEcuScan.Status.SETUP_ERROR) {
                unscannedNames.add(mod.name + " (" + mod.txId + "→" + mod.rxId + ")");
                continue;
            }
            if (!mod.responded()) {
                absentNames.add(mod.name + " (" + mod.txId + "→" + mod.rxId + ")");
                continue;
            }
            diagPanel.addView(buildModuleCard(mod));
        }

        if (!unscannedNames.isEmpty()) {
            LinearLayout unscannedFooter = new LinearLayout(this);
            unscannedFooter.setOrientation(LinearLayout.VERTICAL);
            unscannedFooter.setPadding(dp(14), dp(12), dp(14), dp(12));
            unscannedFooter.setBackground(theme.borderedPanel(theme.amberBg, theme.amberText, dp(13), dp(1)));
            LinearLayout.LayoutParams ulp = new LinearLayout.LayoutParams(-1, -2);
            ulp.topMargin = dp(10);
            unscannedFooter.setLayoutParams(ulp);

            TextView uTitle = new TextView(this);
            uTitle.setText("Unscanned modules (" + unscannedNames.size() + " — adapter rejected CAN setup)");
            uTitle.setTextSize(13);
            uTitle.setTypeface(Typeface.DEFAULT_BOLD);
            uTitle.setTextColor(theme.amberText);
            unscannedFooter.addView(uTitle);

            TextView uList = new TextView(this);
            StringBuilder usb = new StringBuilder();
            for (int i = 0; i < unscannedNames.size(); i++) {
                if (i > 0) usb.append(" · ");
                usb.append(unscannedNames.get(i));
            }
            uList.setText(usb.toString());
            uList.setTextSize(12);
            uList.setTextColor(theme.amberText);
            uList.setPadding(0, dp(4), 0, 0);
            unscannedFooter.addView(uList);
            diagPanel.addView(unscannedFooter);
        }

        if (!absentNames.isEmpty()) {
            LinearLayout footer = new LinearLayout(this);
            footer.setOrientation(LinearLayout.VERTICAL);
            footer.setPadding(dp(14), dp(12), dp(14), dp(12));
            footer.setBackground(theme.borderedPanel(theme.surfaceMuted, theme.border, dp(13), dp(1)));
            LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(-1, -2);
            flp.topMargin = dp(10);
            footer.setLayoutParams(flp);

            TextView fTitle = new TextView(this);
            fTitle.setText("No reply on CAN (" + absentNames.size() + " — not fitted or asleep)");
            fTitle.setTextSize(13);
            fTitle.setTypeface(Typeface.DEFAULT_BOLD);
            fTitle.setTextColor(theme.textSecondary);
            footer.addView(fTitle);

            TextView fList = new TextView(this);
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < absentNames.size(); i++) {
                if (i > 0) sb.append(" · ");
                sb.append(absentNames.get(i));
            }
            fList.setText(sb.toString());
            fList.setTextSize(12);
            fList.setTextColor(theme.textSecondary);
            fList.setPadding(0, dp(4), 0, 0);
            footer.addView(fList);
            diagPanel.addView(footer);
        }
    }

    private View buildModuleCard(MultiEcuScan.ModuleResult mod) {
        boolean isFault = mod.status == MultiEcuScan.Status.FAULT;
        boolean isErr = mod.status == MultiEcuScan.Status.ERROR;
        int stroke = isFault ? theme.rust : (isErr ? theme.amberText : theme.border);
        int fill = isFault ? theme.rustBg : theme.surface;

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(14), dp(12), dp(14), dp(12));
        card.setBackground(theme.borderedPanel(fill, stroke, dp(14), dp(1)));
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
        nameView.setTextColor(theme.textPrimary);
        topRow.addView(nameView, new LinearLayout.LayoutParams(0, -2, 1f));

        TextView badge = new TextView(this);
        String badgeText = isFault
                ? mod.dtcs.size() + (mod.dtcs.size() == 1 ? " FAULT" : " FAULTS")
                : (isErr ? "READ ERR" : "OK");
        badge.setText(badgeText);
        badge.setTextSize(12);
        badge.setTypeface(Typeface.DEFAULT_BOLD);
        badge.setTextColor(isFault ? Color.WHITE : (isErr ? theme.amberText : theme.accentSoftText));
        badge.setPadding(dp(10), dp(4), dp(10), dp(4));
        badge.setBackground(theme.panel(isFault ? theme.rust : (isErr ? theme.amberBg : theme.accentSoft), dp(10)));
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
            metaView.setTextColor(theme.textSecondary);
            metaView.setPadding(0, dp(3), 0, 0);
            card.addView(metaView);
        }

        for (EtacsDtc.Entry dtc : mod.dtcs) {
            LinearLayout dtcBox = new LinearLayout(this);
            dtcBox.setOrientation(LinearLayout.VERTICAL);
            dtcBox.setPadding(dp(10), dp(8), dp(10), dp(8));
            dtcBox.setBackground(theme.borderedPanel(theme.surface, dtc.codingRelated ? theme.amberText : theme.border, dp(10), dp(1)));
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(-1, -2);
            dlp.topMargin = dp(6);
            dtcBox.setLayoutParams(dlp);

            TextView codeLine = new TextView(this);
            StringBuilder cl = new StringBuilder(dtc.displayCode());
            if (!dtc.rawCodeHex.isEmpty()) cl.append(" [").append(dtc.rawCodeHex).append(']');
            cl.append("  (").append(dtc.stateLabel);
            if (dtc.status >= 0) cl.append(String.format(Locale.ROOT, ", 0x%02X", dtc.status));
            cl.append(')');
            if (dtc.codingRelated) cl.append("  [coding]");
            codeLine.setText(cl.toString());
            codeLine.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
            codeLine.setTextSize(13);
            codeLine.setTextColor(dtc.codingRelated ? theme.amberText : theme.rust);
            dtcBox.addView(codeLine);

            TextView descLine = new TextView(this);
            descLine.setText(dtc.fullDescription());
            descLine.setTextSize(13);
            descLine.setTextColor(theme.textPrimary);
            descLine.setPadding(0, dp(2), 0, 0);
            dtcBox.addView(descLine);

            if (!dtc.hint.isEmpty()) {
                TextView hintLine = new TextView(this);
                hintLine.setText("Check: " + dtc.hint);
                hintLine.setTextSize(12);
                hintLine.setTextColor(theme.textSecondary);
                hintLine.setPadding(0, dp(3), 0, 0);
                dtcBox.addView(hintLine);
            }
            card.addView(dtcBox);
        }

        if (isFault && btReady && !isSessionActive()) {
            Button clrBtn = makeOutlinedButton("Clear " + mod.name + " DTCs…",
                    theme.surface, theme.rust, theme.rust,
                    v -> confirmClearModuleDtcs(mod));
            clrBtn.setTextSize(12);
            clrBtn.setMinHeight(dp(38));
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(-1, -2);
            blp.topMargin = dp(8);
            card.addView(clrBtn, blp);
        }
        return card;
    }

    private void renderVehicleInfoCards(ObdVehicleInfo.Report info) {
        LinearLayout banner = new LinearLayout(this);
        banner.setOrientation(LinearLayout.VERTICAL);
        banner.setPadding(dp(14), dp(12), dp(14), dp(12));
        banner.setBackground(theme.borderedPanel(
                info.hasAnyData() ? theme.accentSoft : theme.amberBg,
                info.hasAnyData() ? theme.accent : theme.amberText, dp(14), dp(1)));

        TextView head = new TextView(this);
        head.setText(info.headline());
        head.setTextSize(16);
        head.setTypeface(Typeface.DEFAULT_BOLD);
        head.setTextColor(info.hasAnyData() ? theme.accentSoftText : theme.amberText);
        banner.addView(head);

        TextView sub = new TextView(this);
        sub.setText("Mode 09 Engine Vehicle & Calibration Info · ECU " + info.source + " · " + shortTime(info.timestamp));
        sub.setTextSize(12);
        sub.setTextColor(theme.textSecondary);
        sub.setPadding(0, dp(3), 0, 0);
        banner.addView(sub);
        diagPanel.addView(banner, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout idCard = new LinearLayout(this);
        idCard.setOrientation(LinearLayout.VERTICAL);
        idCard.setPadding(dp(14), dp(12), dp(14), dp(12));
        idCard.setBackground(theme.borderedPanel(theme.surface, theme.border, dp(14), dp(1)));
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(-1, -2);
        ilp.topMargin = dp(8);
        idCard.setLayoutParams(ilp);

        addKeyValueRow(idCard, "VIN (09 02)", !info.maskedVin.isEmpty() ? info.maskedVin : ObdVehicleInfo.stateLabel(info.vinState), false);
        addKeyValueRow(idCard, "Calibration ID (09 04)", !info.calibrationIds.isEmpty()
                ? joinList(info.calibrationIds, "\n") : ObdVehicleInfo.stateLabel(info.calIdState), true);
        addKeyValueRow(idCard, "Calibration CVN (09 06)", !info.cvns.isEmpty()
                ? joinList(info.cvns, ", ") : ObdVehicleInfo.stateLabel(info.cvnState), true);
        diagPanel.addView(idCard);

        LinearLayout iptCard = new LinearLayout(this);
        iptCard.setOrientation(LinearLayout.VERTICAL);
        iptCard.setPadding(dp(14), dp(12), dp(14), dp(12));
        iptCard.setBackground(theme.borderedPanel(theme.surface, theme.border, dp(14), dp(1)));
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(-1, -2);
        plp.topMargin = dp(8);
        iptCard.setLayoutParams(plp);

        TextView iptTitle = new TextView(this);
        iptTitle.setText(info.ipt != null
                ? ("In-Use Monitor Performance (" + (info.ipt.compression ? "Diesel · 09 0B" : "Petrol · 09 08") + ")")
                : "In-Use Monitor Performance (09 08 / 09 0B)");
        iptTitle.setTextSize(14);
        iptTitle.setTypeface(Typeface.DEFAULT_BOLD);
        iptTitle.setTextColor(theme.textPrimary);
        iptCard.addView(iptTitle);

        if (info.ipt == null) {
            TextView none = new TextView(this);
            none.setText(ObdVehicleInfo.stateLabel(info.iptState));
            none.setTextSize(13);
            none.setTextColor(theme.textSecondary);
            none.setPadding(0, dp(4), 0, 0);
            iptCard.addView(none);
        } else {
            addKeyValueRow(iptCard, "OBD monitoring conditions", Integer.toString(info.ipt.obdConditions), false);
            addKeyValueRow(iptCard, "Ignition cycles", Integer.toString(info.ipt.ignitionCycles), false);
            for (ObdVehicleInfo.IptRatio r : info.ipt.ratios) {
                addKeyValueRow(iptCard, r.monitor, r.formattedRatio(), false);
            }
        }
        diagPanel.addView(iptCard);
    }

    private void addKeyValueRow(LinearLayout parent, String label, String value, boolean mono) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(6);
        row.setLayoutParams(lp);

        TextView k = new TextView(this);
        k.setText(label);
        k.setTextSize(11);
        k.setTypeface(Typeface.DEFAULT_BOLD);
        k.setTextColor(theme.textSecondary);
        row.addView(k);

        TextView v = new TextView(this);
        v.setText(value);
        v.setTextSize(13);
        if (mono) v.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        else v.setTypeface(Typeface.DEFAULT_BOLD);
        v.setTextColor(theme.textPrimary);
        v.setPadding(0, dp(1), 0, 0);
        row.addView(v);
        parent.addView(row);
    }

    private void renderBatteryCards(BatteryTest.Report r) {
        boolean warn = r.hasWarning();
        LinearLayout banner = new LinearLayout(this);
        banner.setOrientation(LinearLayout.VERTICAL);
        banner.setPadding(dp(14), dp(12), dp(14), dp(12));
        banner.setBackground(theme.borderedPanel(
                warn ? theme.amberBg : theme.accentSoft,
                warn ? theme.amberText : theme.accent, dp(14), dp(1)));

        TextView head = new TextView(this);
        head.setText(r.headline());
        head.setTextSize(15);
        head.setTypeface(Typeface.DEFAULT_BOLD);
        head.setTextColor(warn ? theme.amberText : theme.accentSoftText);
        banner.addView(head);

        TextView sub = new TextView(this);
        sub.setText(String.format(Locale.ROOT, "Samples: %d · Duration: %.1f s%s",
                r.sampleCount, r.durationMs / 1000.0,
                r.latestRpm >= 0 ? String.format(Locale.ROOT, " · %.0f rpm", r.latestRpm) : ""));
        sub.setTextSize(12);
        sub.setTextColor(theme.textSecondary);
        sub.setPadding(0, dp(3), 0, 0);
        banner.addView(sub);
        diagPanel.addView(banner, new LinearLayout.LayoutParams(-1, -2));

        if (r.voltageSeries.size() >= 2) {
            LinearLayout curveCard = new LinearLayout(this);
            curveCard.setOrientation(LinearLayout.VERTICAL);
            curveCard.setPadding(dp(14), dp(10), dp(14), dp(10));
            curveCard.setBackground(theme.borderedPanel(theme.surface, theme.border, dp(14), dp(1)));
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-1, -2);
            clp.topMargin = dp(8);
            curveCard.setLayoutParams(clp);

            TextView ct = new TextView(this);
            ct.setText("Voltage Curve (V)");
            ct.setTextSize(12);
            ct.setTypeface(Typeface.DEFAULT_BOLD);
            ct.setTextColor(theme.textSecondary);
            curveCard.addView(ct);

            SparklineView spark = new SparklineView(this, r.voltageSeries,
                    warn ? theme.rust : theme.accent, theme.border);
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-1, dp(86));
            slp.topMargin = dp(6);
            curveCard.addView(spark, slp);
            diagPanel.addView(curveCard);
        }

        diagPanel.addView(buildBatteryPhaseCard(
                "1. Resting voltage (ignition ON, engine OFF)",
                r.restingGrade == BatteryTest.Grade.NOT_OBSERVED
                        ? "Not observed"
                        : String.format(Locale.ROOT, "%.2f V", r.restingVolts),
                r.restingGrade,
                r.restingGrade == BatteryTest.Grade.NOT_OBSERVED
                        ? "Keep ignition ON (0 RPM) for a couple seconds before starting."
                        : "Target ≥ 12.4 V before starting or writing ETACS."));

        diagPanel.addView(buildBatteryPhaseCard(
                "2. Cranking dip minimum (starter load)",
                r.crankGrade == BatteryTest.Grade.NOT_OBSERVED
                        ? "Not observed"
                        : String.format(Locale.ROOT, "%.2f V", r.crankMinVolts),
                r.crankGrade,
                r.crankGrade == BatteryTest.Grade.NOT_OBSERVED
                        ? "Start the engine during the test to capture starter voltage dip."
                        : "Healthy batteries stay ≥ 10.2 V while cranking."));

        diagPanel.addView(buildBatteryPhaseCard(
                "3. Charging / Alternator output (engine running)",
                r.chargingGrade == BatteryTest.Grade.NOT_OBSERVED
                        ? "Not observed"
                        : String.format(Locale.ROOT, "%.2f V avg (peak %.2f V)", r.chargingVolts, r.chargingMaxVolts),
                r.chargingGrade,
                r.chargingGrade == BatteryTest.Grade.NOT_OBSERVED
                        ? "Start the engine and let it idle to verify alternator charging."
                        : "Healthy charging range: 13.6–14.8 V."));
    }

    private View buildBatteryPhaseCard(String title, String value, BatteryTest.Grade grade, String hint) {
        boolean isGood = grade == BatteryTest.Grade.GOOD;
        boolean isBad = grade == BatteryTest.Grade.WEAK || grade == BatteryTest.Grade.OVERCHARGING;
        boolean isMid = grade == BatteryTest.Grade.BORDERLINE;
        int stroke = isBad ? theme.rust : (isMid ? theme.amberText : theme.border);
        int fill = isBad ? theme.rustBg : (isMid ? theme.amberBg : theme.surface);

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(14), dp(11), dp(14), dp(11));
        card.setBackground(theme.borderedPanel(fill, stroke, dp(13), dp(1)));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(8);
        card.setLayoutParams(lp);

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);

        TextView t = new TextView(this);
        t.setText(title);
        t.setTextSize(13);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setTextColor(theme.textPrimary);
        top.addView(t, new LinearLayout.LayoutParams(0, -2, 1f));

        TextView pill = new TextView(this);
        pill.setText(BatteryTest.gradeLabel(grade).toUpperCase(Locale.ROOT));
        pill.setTextSize(11);
        pill.setTypeface(Typeface.DEFAULT_BOLD);
        pill.setTextColor(isBad ? Color.WHITE : (isMid ? theme.amberText : (isGood ? theme.accentSoftText : theme.textSecondary)));
        pill.setPadding(dp(9), dp(3), dp(9), dp(3));
        pill.setBackground(theme.panel(
                isBad ? theme.rust : (isMid ? theme.amberBg : (isGood ? theme.accentSoft : theme.surfaceMuted)), dp(9)));
        top.addView(pill, new LinearLayout.LayoutParams(-2, -2));
        card.addView(top);

        TextView v = new TextView(this);
        v.setText(value);
        v.setTextSize(17);
        v.setTypeface(Typeface.DEFAULT_BOLD);
        v.setTextColor(isBad ? theme.rust : theme.textPrimary);
        v.setPadding(0, dp(4), 0, 0);
        card.addView(v);

        TextView h = new TextView(this);
        h.setText(hint);
        h.setTextSize(12);
        h.setTextColor(theme.textSecondary);
        h.setPadding(0, dp(2), 0, 0);
        card.addView(h);
        return card;
    }

    private void openBackupCherryPick() {
        if (!editor.canEditOffline() || editor.activeCapture == null
                || !editor.activeCapture.hasKnownSupportedPart()
                || activeTab == TAB_SUMMARY || isSessionActive() || !canPresentDialog()) return;
        final EtacsCatalog.Bank bank = activeTab == TAB_CUSTOM ? EtacsCatalog.Bank.CUSTOM : EtacsCatalog.Bank.VARIANT;
        final String activePart = editor.activeCapture.part;
        final int scanToken = ++libraryScanToken;
        final Context appCtx = getApplicationContext();
        setStatusText("Scanning Backup Library for matching " + activePart + " " + bank.name() + " backups…");
        new Thread(() -> {
            List<BackupLibrary.Entry> all = collectBackupLibrary(appCtx);
            List<BackupLibrary.Entry> matching = new ArrayList<>();
            for (BackupLibrary.Entry e : all) {
                if (e.valid && e.bank == bank
                        && !e.part.isEmpty() && EtacsCatalog.supportsPart(e.part)
                        && e.part.equalsIgnoreCase(activePart)) {
                    matching.add(e);
                }
            }
            ui.post(() -> {
                if (scanToken != libraryScanToken || !canPresentDialog() || isSessionActive()) return;
                if (matching.isEmpty()) {
                    setStatusText("No valid " + activePart + " "
                            + (bank == EtacsCatalog.Bank.CUSTOM ? ".cuf" : ".kon") + " backups found in library.");
                    Toast.makeText(this, "Save a matching " + activePart + " backup first or open one in Backup Library.", Toast.LENGTH_LONG).show();
                    return;
                }
                String[] titles = new String[matching.size()];
                for (int i = 0; i < matching.size(); i++) {
                    BackupLibrary.Entry e = matching.get(i);
                    titles[i] = e.displayTitle() + "\n" + e.displaySubtitle();
                }
                dialog()
                        .setTitle("Choose " + activePart + " backup to cherry-pick")
                        .setItems(titles, (d, which) -> showCherryPickChecklist(bank, matching.get(which), scanToken))
                        .setNegativeButton("Cancel", null)
                        .show();
            });
        }, "backup-cherry-pick").start();
    }

    private void showCherryPickChecklist(EtacsCatalog.Bank bank, BackupLibrary.Entry backup, int scanToken) {
        if (scanToken != libraryScanToken || !canPresentDialog() || isSessionActive()
                || !editor.canEditOffline() || editor.activeCapture == null
                || !editor.activeCapture.hasKnownSupportedPart()
                || !backup.part.equalsIgnoreCase(editor.activeCapture.part)) return;
        byte[] current = bank == EtacsCatalog.Bank.CUSTOM ? editor.stagedCustom : editor.stagedVariant;
        List<BackupDiff.FieldDiff> allDiffs = BackupDiff.diff(bank, current, backup.codingBytes);
        if (allDiffs.isEmpty()) {
            Toast.makeText(this, "All decoded settings already match " + backup.fileName + ".", Toast.LENGTH_LONG).show();
            return;
        }
        List<BackupDiff.FieldDiff> applicable = new ArrayList<>();
        int skippedCount = 0;
        for (BackupDiff.FieldDiff fd : allDiffs) {
            if (fd.applicable) applicable.add(fd);
            else skippedCount++;
        }
        if (applicable.isEmpty()) {
            Toast.makeText(this, "Only non-applicable (Cannot select / unknown) differences found.", Toast.LENGTH_LONG).show();
            return;
        }
        String[] labels = new String[applicable.size()];
        boolean[] checked = new boolean[applicable.size()];
        for (int i = 0; i < applicable.size(); i++) {
            labels[i] = applicable.get(i).summaryLine();
            checked[i] = false;
        }
        String title = "Cherry-pick from " + backup.fileName
                + (skippedCount > 0 ? " (" + skippedCount + " skipped)" : "");
        dialog()
                .setTitle(title)
                .setMultiChoiceItems(labels, checked, (d, which, isChecked) -> checked[which] = isChecked)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Stage selected", (d, w) -> {
                    if (scanToken != libraryScanToken || isSessionActive() || !editor.canEditOffline()
                            || editor.activeCapture == null
                            || !backup.part.equalsIgnoreCase(editor.activeCapture.part)) return;
                    List<BackupDiff.FieldDiff> chosen = new ArrayList<>();
                    for (int i = 0; i < applicable.size(); i++) {
                        if (checked[i]) chosen.add(applicable.get(i));
                    }
                    if (chosen.isEmpty()) {
                        Toast.makeText(this, "No settings selected.", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    byte[] target = bank == EtacsCatalog.Bank.CUSTOM ? editor.stagedCustom : editor.stagedVariant;
                    BackupDiff.ApplyOutcome out = BackupDiff.applySelected(chosen, target);
                    renderReportView();
                    Toast.makeText(this, "Staged " + out.applied + (out.applied == 1 ? " setting" : " settings")
                            + " from " + backup.fileName + ".", Toast.LENGTH_LONG).show();
                })
                .show();
    }

    private File historyDir() {
        return new File(getFilesDir(), "history");
    }

    private void rememberProfileForAdapter(String adapterAddr, String profileKey) {
        if (prefs == null || adapterAddr == null || adapterAddr.isEmpty()
                || profileKey == null || profileKey.isEmpty()
                || "OBD Vehicle".equals(profileKey) || profileKey.startsWith("OBD ")) return;
        prefs.edit().putString(PREF_LAST_PROFILE_PREFIX + adapterAddr, profileKey).apply();
    }

    private String rememberedProfileForAdapter(String adapterAddr) {
        if (prefs == null || adapterAddr == null || adapterAddr.isEmpty()) return "";
        return prefs.getString(PREF_LAST_PROFILE_PREFIX + adapterAddr, "");
    }

    private String vehicleNickname(String profileKey) {
        if (profileKey == null || profileKey.isEmpty()) return "";
        return prefs.getString(PREF_NICK_PREFIX + profileKey, "");
    }

    private String selectedAdapterAddress() {
        int index = picker != null ? picker.getSelectedItemPosition() - 1 : -1;
        if (index < 0 || index >= devices.size()) return "";
        String addr = devices.get(index).getAddress();
        return addr == null ? "" : addr.trim();
    }

    /**
     * Collects previously known stable vehicle profile keys for optional explicit selection when
     * starting a trip (#135). Never returns nicknames and never auto-selects unverified profiles.
     */
    private List<String> knownStableProfileKeys() {
        Set<String> keys = new LinkedHashSet<>();
        if (prefs != null) {
            for (Map.Entry<String, ?> e : prefs.getAll().entrySet()) {
                String k = e.getKey();
                if (k == null) continue;
                if (k.startsWith(PREF_LAST_PROFILE_PREFIX) && e.getValue() instanceof String) {
                    String stable = TripRecorder.sanitizeStableProfileKey((String) e.getValue());
                    if (!stable.isEmpty()) keys.add(stable);
                } else if (k.startsWith(PREF_NICK_PREFIX)) {
                    String stable = TripRecorder.sanitizeStableProfileKey(k.substring(PREF_NICK_PREFIX.length()));
                    if (!stable.isEmpty()) keys.add(stable);
                }
            }
        }
        return new ArrayList<>(keys);
    }

    private void saveDiagnosticHistoryAsync(DiagnosticHistory.Record record) {
        if (record == null) return;
        final File dir = historyDir();
        new Thread(() -> DiagnosticHistory.save(dir, record), "diag-history-save").start();
    }

    private void openDiagnosticHistory() {
        if (isSessionActive() || !canPresentDialog()) return;
        final int scanToken = ++libraryScanToken;
        final File dir = historyDir();
        setStatusText("Loading saved diagnostic history…");
        new Thread(() -> {
            List<DiagnosticHistory.Record> records = DiagnosticHistory.loadAll(dir);
            ui.post(() -> {
                if (scanToken != libraryScanToken || !canPresentDialog() || isSessionActive()) return;
                if (records.isEmpty()) {
                    setStatusText("No saved diagnostic scans yet.");
                    dialog()
                            .setTitle("Diagnostic history")
                            .setMessage("No scans recorded yet.\n\nCompleted Multi-ECU Health Scans and Readiness checks are automatically saved here grouped by vehicle profile so you can track new, recurring, and resolved trouble codes over time.")
                            .setPositiveButton("Close", null)
                            .show();
                    return;
                }
                setStatusText("Loaded " + records.size() + (records.size() == 1 ? " saved scan." : " saved scans."));
                String[] items = new String[records.size()];
                for (int i = 0; i < records.size(); i++) {
                    DiagnosticHistory.Record r = records.get(i);
                    items[i] = r.displayTitle(vehicleNickname(r.profileKey)) + "\n" + r.displaySubtitle();
                }
                dialog()
                        .setTitle("Diagnostic history (" + records.size() + ")")
                        .setItems(items, (d, which) -> showHistoryRecordActions(records, records.get(which), scanToken))
                        .setNegativeButton("Close", null)
                        .show();
            });
        }, "diag-history-load").start();
    }

    private void showHistoryRecordActions(List<DiagnosticHistory.Record> all, DiagnosticHistory.Record rec, int scanToken) {
        if (scanToken != libraryScanToken || !canPresentDialog() || isSessionActive()) return;
        List<DiagnosticHistory.Record> sameVehicleHealth = new ArrayList<>();
        List<DiagnosticHistory.Record> ambiguousVehicleHealth = new ArrayList<>();
        List<DiagnosticHistory.Record> otherVehicleHealth = new ArrayList<>();
        if (rec.kind == DiagnosticHistory.Kind.HEALTH) {
            for (DiagnosticHistory.Record r : all) {
                if (r.kind == DiagnosticHistory.Kind.HEALTH && !r.id.equals(rec.id)) {
                    DiagnosticHistory.IdentityMatch match = DiagnosticHistory.matchIdentity(rec, r);
                    if (match == DiagnosticHistory.IdentityMatch.CONFIRMED_SAME) {
                        sameVehicleHealth.add(r);
                    } else if (match == DiagnosticHistory.IdentityMatch.AMBIGUOUS) {
                        ambiguousVehicleHealth.add(r);
                    } else {
                        otherVehicleHealth.add(r);
                    }
                }
            }
        }
        List<String> opts = new ArrayList<>();
        opts.add("View summary");
        if (!sameVehicleHealth.isEmpty()) opts.add("Compare with another scan of this vehicle…");
        if (!ambiguousVehicleHealth.isEmpty()) opts.add("Compare with another scan (unconfirmed identity)…");
        if (!otherVehicleHealth.isEmpty()) opts.add("Compare with another vehicle (different profile)…");
        opts.add("Set vehicle nickname (" + rec.profileKey + ")");

        dialog()
                .setTitle(rec.displayTitle(vehicleNickname(rec.profileKey)))
                .setItems(opts.toArray(new String[0]), (d, which) -> {
                    if (scanToken != libraryScanToken || !canPresentDialog() || isSessionActive()) return;
                    String c = opts.get(which);
                    if (c.startsWith("View")) {
                        StringBuilder sb = new StringBuilder();
                        sb.append(rec.displayTitle(vehicleNickname(rec.profileKey))).append('\n')
                          .append(rec.displaySubtitle());
                        for (DiagnosticHistory.ModuleRecord m : rec.modules) {
                            if (m.status == MultiEcuScan.Status.NO_REPLY) continue;
                            sb.append("\n• ").append(m.name);
                            if (!m.partNumber.isEmpty()) sb.append(" · ").append(m.partNumber);
                            sb.append(" — ").append(m.status.name());
                            for (String code : m.dtcCodes) {
                                sb.append("\n    ").append(code);
                            }
                        }
                        if (rec.kind == DiagnosticHistory.Kind.READINESS && !rec.freezeDtc.isEmpty()) {
                            sb.append("\nFreeze frame DTC · ").append(rec.freezeDtc);
                        }
                        clearDiagnosticResults();
                        loadCaptureIntoEditor(null, false, true);
                        started = rec.timestamp;
                        reportStatus = "Viewing saved history snapshot.";
                        summaryText = sb.toString();
                        activeStandaloneComparison = summaryText;
                        activeTab = TAB_SUMMARY;
                        showRawLog = true;
                        setStatusText("Viewing saved scan from " + rec.timestamp);
                        renderReportView();
                    } else if (c.startsWith("Compare with another scan of this vehicle")) {
                        pickHistoryComparisonTarget(rec, sameVehicleHealth, DiagnosticHistory.IdentityMatch.CONFIRMED_SAME, scanToken);
                    } else if (c.startsWith("Compare with another scan (unconfirmed")) {
                        pickHistoryComparisonTarget(rec, ambiguousVehicleHealth, DiagnosticHistory.IdentityMatch.AMBIGUOUS, scanToken);
                    } else if (c.startsWith("Compare with another vehicle")) {
                        pickHistoryComparisonTarget(rec, otherVehicleHealth, DiagnosticHistory.IdentityMatch.DIFFERENT, scanToken);
                    } else if (c.startsWith("Set vehicle")) {
                        promptVehicleNickname(rec.profileKey);
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void compareCurrentHealthWithHistory(MultiEcuScan.Report currentHealth) {
        compareCurrentHealthWithHistory(currentHealth, "", "");
    }

    private void compareCurrentHealthWithHistory(MultiEcuScan.Report currentHealth, String maskedVin, String vehicleId) {
        if (currentHealth == null || isSessionActive() || !canPresentDialog()) return;
        final int scanToken = ++libraryScanToken;
        final File dir = historyDir();
        // Derive profile strictly from the live scan/inspection itself (never from an unrelated offline capture, #55, #77).
        final DiagnosticHistory.Record currentRec = DiagnosticHistory.fromHealthReport(
                currentHealth, maskedVin, vehicleId, System.currentTimeMillis());
        new Thread(() -> {
            List<DiagnosticHistory.Record> healthRecs = DiagnosticHistory.filterByKind(
                    DiagnosticHistory.loadAll(dir), DiagnosticHistory.Kind.HEALTH);
            List<DiagnosticHistory.Record> confirmedSame = new ArrayList<>();
            List<DiagnosticHistory.Record> ambiguousSame = new ArrayList<>();
            List<DiagnosticHistory.Record> otherProfile = new ArrayList<>();
            for (DiagnosticHistory.Record r : healthRecs) {
                if (r.timestamp.equals(currentHealth.timestamp)) continue;
                DiagnosticHistory.IdentityMatch match = DiagnosticHistory.matchIdentity(currentRec, r);
                if (match == DiagnosticHistory.IdentityMatch.CONFIRMED_SAME) confirmedSame.add(r);
                else if (match == DiagnosticHistory.IdentityMatch.AMBIGUOUS) ambiguousSame.add(r);
                else otherProfile.add(r);
            }
            ui.post(() -> {
                if (scanToken != libraryScanToken || !canPresentDialog() || isSessionActive()) return;
                if (!confirmedSame.isEmpty()) {
                    pickHistoryComparisonTarget(currentRec, confirmedSame, DiagnosticHistory.IdentityMatch.CONFIRMED_SAME, scanToken);
                } else if (!ambiguousSame.isEmpty()) {
                    dialog()
                            .setTitle("Unconfirmed vehicle identity (" + currentRec.profileKey + ")")
                            .setMessage("Found " + ambiguousSame.size() + " earlier scan" + (ambiguousSame.size() == 1 ? "" : "s")
                                    + " matching " + currentRec.profileKey + ", but VIN/vehicle ID was not recorded on at least one scan.\n\n"
                                    + "Comparison will display neutral differences rather than assuming the same physical vehicle.")
                            .setNegativeButton("Cancel", null)
                            .setPositiveButton("Compare scans…",
                                    (d, w) -> pickHistoryComparisonTarget(currentRec, ambiguousSame, DiagnosticHistory.IdentityMatch.AMBIGUOUS, scanToken))
                            .show();
                } else if (!otherProfile.isEmpty()) {
                    dialog()
                            .setTitle("No prior scan for " + currentRec.profileKey)
                            .setMessage("There are no earlier health scans saved for " + currentRec.profileKey
                                    + ", but " + otherProfile.size() + " scan" + (otherProfile.size() == 1 ? "" : "s")
                                    + " exist for another vehicle profile.\n\nCross-vehicle comparisons show neutral differences rather than new/resolved faults.")
                            .setNegativeButton("Cancel", null)
                            .setPositiveButton("Compare other vehicle…",
                                    (d, w) -> pickHistoryComparisonTarget(currentRec, otherProfile, DiagnosticHistory.IdentityMatch.DIFFERENT, scanToken))
                            .show();
                } else {
                    Toast.makeText(this, "No previous health scan saved yet to compare against.", Toast.LENGTH_LONG).show();
                }
            });
        }, "diag-history-cmp").start();
    }

    private void pickHistoryComparisonTarget(DiagnosticHistory.Record primary,
                                             List<DiagnosticHistory.Record> candidates,
                                             DiagnosticHistory.IdentityMatch category, int scanToken) {
        if (scanToken != libraryScanToken || !canPresentDialog() || isSessionActive()) return;
        String[] labels = new String[candidates.size()];
        for (int i = 0; i < candidates.size(); i++) {
            DiagnosticHistory.Record r = candidates.get(i);
            labels[i] = r.displayTitle(vehicleNickname(r.profileKey)) + "\n" + r.displaySubtitle();
        }
        String title = category == DiagnosticHistory.IdentityMatch.DIFFERENT
                ? "Compare with another vehicle (different profile)"
                : (category == DiagnosticHistory.IdentityMatch.AMBIGUOUS
                ? "Compare against scan (unconfirmed identity)"
                : "Compare against which scan?");
        dialog()
                .setTitle(title)
                .setItems(labels, (d, which) -> {
                    if (scanToken != libraryScanToken || !canPresentDialog() || isSessionActive()) return;
                    DiagnosticHistory.Record other = candidates.get(which);
                    DiagnosticHistory.Record older = primary.savedAtMs >= other.savedAtMs ? other : primary;
                    DiagnosticHistory.Record newer = primary.savedAtMs >= other.savedAtMs ? primary : other;
                    DiagnosticHistory.DiffResult diff = DiagnosticHistory.compareHealth(older, newer);
                    clearDiagnosticResults();
                    loadCaptureIntoEditor(null, false, true);
                    started = VehicleCheck.timestamp();
                    reportStatus = diff.ambiguousIdentity
                            ? "Diagnostic scan comparison (unconfirmed vehicle identity)."
                            : (diff.differentProfiles
                            ? "Cross-vehicle diagnostic comparison (different profiles)."
                            : "Diagnostic scan comparison.");
                    summaryText = diff.text;
                    activeStandaloneComparison = diff.text;
                    activeTab = TAB_SUMMARY;
                    showRawLog = true;
                    if (diff.ambiguousIdentity) {
                        setStatusText("Compared scans (unconfirmed identity: " + diff.newFaults.size() + " only in B, "
                                + diff.recurringFaults.size() + " in both, " + diff.resolvedFaults.size() + " only in A).");
                    } else if (diff.differentProfiles) {
                        setStatusText("Compared different vehicles (" + diff.newFaults.size() + " only in B, "
                                + diff.recurringFaults.size() + " in both, " + diff.resolvedFaults.size() + " only in A).");
                    } else {
                        setStatusText("Compared scans (" + diff.newFaults.size() + " new, "
                                + diff.recurringFaults.size() + " recurring, " + diff.resolvedFaults.size() + " resolved).");
                    }
                    renderReportView();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void promptVehicleNickname(String profileKey) {
        if (!canPresentDialog()) return;
        EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setHint("e.g. 2012 ASX 1.8 DI-D");
        input.setText(vehicleNickname(profileKey));
        input.setTextColor(theme.textPrimary);
        input.setPadding(dp(16), dp(12), dp(16), dp(12));
        dialog()
                .setTitle("Vehicle nickname")
                .setMessage("Profile: " + profileKey)
                .setView(input)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Save", (d, w) -> {
                    String nick = input.getText().toString().trim();
                    prefs.edit().putString(PREF_NICK_PREFIX + profileKey, nick).apply();
                    Toast.makeText(this, nick.isEmpty() ? "Nickname cleared." : "Saved nickname: " + nick, Toast.LENGTH_SHORT).show();
                })
                .show();
    }

    private static String joinList(List<String> items, String sep) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) sb.append(sep);
            sb.append(items.get(i));
        }
        return sb.toString();
    }

    private static String shortTime(String ts) {
        if (ts == null || ts.length() < 19) return ts == null ? "" : ts;
        return ts.substring(11, 19);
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
            empty.setTextColor(theme.textSecondary);
            empty.setPadding(dp(8), dp(14), dp(8), dp(14));
            editorList.addView(empty);
        }
    }

    private View buildSettingCard(EtacsCatalog.Field field, int origCode, int curCode, boolean modified) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(14), dp(12), dp(14), dp(12));
        card.setBackground(theme.rippleBordered(
                modified ? theme.amberBg : theme.surface,
                modified ? theme.amberText : theme.border, dp(13), dp(1)));
        card.setClickable(true);
        card.setFocusable(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(8);
        card.setLayoutParams(lp);

        TextView title = new TextView(this);
        title.setText(field.name);
        title.setTextSize(15);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(theme.textPrimary);
        card.addView(title);

        TextView value = new TextView(this);
        String valText = modified
                ? "MODIFIED: " + field.labelFor(origCode) + "  →  " + field.labelFor(curCode)
                : field.labelFor(curCode);
        value.setText(valText + "   [" + field.positionTag() + String.format(Locale.ROOT, " = 0x%X]", curCode));
        value.setTextSize(14);
        value.setTextColor(modified ? theme.amberText : theme.accentSoftText);
        if (modified) value.setTypeface(Typeface.DEFAULT_BOLD);
        value.setPadding(0, dp(3), 0, 0);
        card.addView(value);

        if (!field.warning.isEmpty()) {
            TextView warn = new TextView(this);
            warn.setText("! " + field.warning);
            warn.setTextSize(12);
            warn.setTextColor(theme.rust);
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

        AlertDialog.Builder dlg = dialog()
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
            setStatusText("Wait for the active session to finish before starting another write.");
            scroll.scrollTo(0, 0);
            return;
        }
        if (!canPresentDialog()) return;
        if (picker.getSelectedItemPosition() <= 0) {
            setStatusText("Choose your OBD adapter first before writing.");
            scroll.scrollTo(0, 0);
            return;
        }
        boolean isVariant = bank == EtacsCatalog.Bank.VARIANT;

        if (!isRestore) {
            // Block damaged, unknown-part, offline-loaded, or wrong-adapter files from direct staged writes (#20, #21, #125).
            if (!editor.canDirectWriteForAdapter(bank, selectedAdapterAddress())) {
                String reason = editor.isDamagedCapture()
                        ? "Damaged coding files are inspection-only and cannot be written to ETACS."
                        : (editor.activeCapture != null && !editor.activeCapture.hasKnownSupportedPart()
                        ? "Cannot write without a verified, supported ETACS part number."
                        : "Direct staged writes require a live ETACS read from the currently selected adapter. Read ETACS live or export and use Restore backup.");
                setStatusText(reason);
                Toast.makeText(this, reason, Toast.LENGTH_LONG).show();
                return;
            }
            // Mandatory backup gate for live edits (restoring a verified backup file is already backed up)
            if (!isVariant && !editor.exportedCuf) {
                dialog()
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
                dialog()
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
            setStatusText(msg);
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
            return;
        }

        Etacs.Capture cap = editor.activeCapture;
        byte[] expectedBaseline = isRestore ? null
                : (isVariant ? cap.variantData : cap.customData);
        String expectedVin = isRestore ? null : (cap.vin == null ? "" : cap.vin);
        String expectedSw = isRestore ? null : (cap.software == null ? "" : cap.software);

        StringBuilder msg = new StringBuilder();
        msg.append("Park with parking brake ON, ignition ON, engine OFF (0 RPM / 0 km/h), and battery 11.5–15.5 V.\n\n");
        msg.append("Target ETACS: ").append(part).append('\n');
        if (!isRestore && expectedVin != null && !expectedVin.isEmpty()) {
            msg.append("Vehicle VIN: ").append(BackupLibrary.maskVin(expectedVin)).append('\n');
        }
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

        dialog()
                .setTitle(isRestore
                        ? (isVariant ? "Confirm Variant restore" : "Confirm Custom restore")
                        : (isVariant ? "Confirm Variant write" : "Confirm Custom write"))
                .setMessage(msg.toString())
                .setNegativeButton("Cancel", null)
                .setPositiveButton(isVariant ? "Write Variant" : "Write Custom", (d, w) -> {
                    startSession(isVariant ? Mode.WRITE_VARIANT : Mode.WRITE_CUSTOM,
                            new VehicleCheck.WriteRequest(part, targetBytes, expectedBaseline, isRestore,
                                    expectedVin, expectedSw));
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
        b.setTextColor(selected ? theme.accentText : theme.accentSoftText);
        b.setBackground(theme.ripplePanel(selected ? theme.accent : theme.accentSoft, dp(11)));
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
        boolean tripRunning = TripSessionHost.shared().isRunning();
        boolean batteryWasRunning = activeBatteryReport != null && activeBatteryReport.running;
        boolean readinessWasRunning = activeReadinessAssist != null && activeReadinessAssist.running;
        boolean enhancedWasRunning = activeEnhancedEngine != null && activeEnhancedEngine.liveActive;
        boolean etacsLiveWasRunning = activeEtacsLive != null && activeEtacsLive.liveActive;
        BatteryTest.Report savedBattery = batteryWasRunning
                ? activeBatteryReport.stopped() : activeBatteryReport;
        ReadinessAssistant.Report savedReadinessAssist = readinessWasRunning
                ? activeReadinessAssist.stopped() : activeReadinessAssist;
        EnhancedEngineScan.Report savedEnhanced = enhancedWasRunning
                ? activeEnhancedEngine.stopped("Live watch stopped when the screen closed.") : activeEnhancedEngine;
        EtacsLiveData.Report savedEtacsLive = etacsLiveWasRunning
                ? activeEtacsLive.stopped("Live watch stopped when the screen closed.") : activeEtacsLive;
        long diagToken = RetainedDiagnostics.shared().save(
                activeHealthReport, activeReadiness, activeTelemetry, activeLiveLog,
                activeVehicleInfo, savedBattery,
                activeAdapterProfile, activeInspection, savedReadinessAssist,
                activeTripSummary, savedEnhanced, savedEtacsLive);

        // #251: Keep summaryText synchronized with whichever live report transitioned to stopped.
        String sumToSave = summaryText;
        if (batteryWasRunning && savedBattery != null) {
            sumToSave = savedBattery.text;
        } else if (readinessWasRunning && savedReadinessAssist != null) {
            sumToSave = savedReadinessAssist.text;
        } else if (enhancedWasRunning && savedEnhanced != null) {
            sumToSave = savedEnhanced.text;
        } else if (etacsLiveWasRunning && savedEtacsLive != null) {
            sumToSave = savedEtacsLive.text;
        }
        boolean oversizeSummary = sumToSave != null && sumToSave.length() > MAX_BUNDLE_SUMMARY_CHARS;
        String boundedSummary = oversizeSummary
                ? (sumToSave.substring(0, MAX_BUNDLE_SUMMARY_CHARS) + "\n… [truncated for saved state]")
                : (sumToSave == null ? "" : sumToSave);
        String boundedStandalone = activeStandaloneComparison != null && activeStandaloneComparison.length() > MAX_BUNDLE_SUMMARY_CHARS
                ? activeStandaloneComparison.substring(0, MAX_BUNDLE_SUMMARY_CHARS)
                : (activeStandaloneComparison == null ? "" : activeStandaloneComparison);

        b.putString("started", started);
        b.putString("reportStatus", writeRunning ? "ETACS write running in background…"
                : (tripRunning ? TripSessionHost.shared().latestStatus()
                : (session == null ? reportStatus : interruption())));
        b.putString("summaryText", boundedSummary);
        b.putBoolean("summaryFromRetained", oversizeSummary && diagToken > 0L);
        b.putString("standaloneCmp", boundedStandalone);
        b.putString("lastAdapterInfo", lastScanAdapterInfo);
        b.putString("tripMetric", activeTripMetric);
        b.putString("selTripProfile", selectedTripProfileKey);
        b.putBoolean("pendTripStart", pendingTripStartAfterPerm);
        b.putBoolean("tripUnsaved", activeTripUnsaved);
        b.putInt("activeTab", activeTab);
        b.putBoolean("liveCap", editor.liveSessionCapture);
        b.putString("cap_adapter", editor.captureAdapterAddress);
        b.putBoolean("expKon", editor.exportedKon);
        b.putBoolean("expCuf", editor.exportedCuf);
        b.putBoolean("pendExpOrig", pendingExportOriginal);
        b.putInt("pendExpReq", pendingExportReq);
        b.putString("pendExpName", pendingExportFileName);
        b.putString("pendVaultZip", pendingVaultZipFile != null ? pendingVaultZipFile.getAbsolutePath() : "");
        b.putString("pendBundleZip", pendingTripBundleZipFile != null ? pendingTripBundleZipFile.getAbsolutePath() : "");
        b.putLong("diagToken", diagToken);
        b.putBoolean("showRawLog", showRawLog);
        b.putBoolean("secDiagOpen", secDiagOpen);
        b.putBoolean("secEtacsOpen", secEtacsOpen);
        b.putBoolean("secToolsOpen", secToolsOpen);
        b.putString("filter", filterBox.getText().toString());
        b.putBoolean("modOnly", modifiedOnlyBox.isChecked());
        b.putString("status", writeRunning ? "ETACS write running in background…"
                : (tripRunning ? TripSessionHost.shared().latestStatus()
                : (session == null ? status.getText().toString() : interruption())));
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
                if (session == null) refresh(true);
                if (!isSessionActive()) launchPendingTripExportsIfReady();
                return;
            }
        }
        TripSessionHost.Completion pendingTrip = TripSessionHost.shared().attach(tripListener);
        if (TripSessionHost.shared().isRunning()) {
            activeTripLive = TripSessionHost.shared().latestLiveState();
            String liveSum = TripSessionHost.shared().latestSummaryText();
            if (liveSum != null && !liveSum.isEmpty()) summaryText = liveSum;
            enterBusyUi(Mode.TRIP_RECORD, TripSessionHost.shared().latestStatus());
            return;
        }
        if (pendingTrip != null) {
            handleTripCompletion(pendingTrip);
            if (session == null) refresh(true);
            if (!isSessionActive()) launchPendingTripExportsIfReady();
            return;
        }
        if (session == null) refresh(false);
        if (!isSessionActive()) {
            launchPendingTripExportsIfReady();
        }
    }

    private void refresh() {
        refresh(false);
    }

    private void refresh(boolean preserveStatusBanner) {
        boolean wasBtReady = btReady;
        String prevStatus = preserveStatusBanner && status != null ? status.getText().toString() : "";
        try {
            permissionNeeded = Build.VERSION.SDK_INT >= 31 && checkSelfPermission(PERMISSION) != PackageManager.PERMISSION_GRANTED;
            btReady = false;
            vehicleActions(false);
            picker.setVisibility(View.GONE);
            adapterCaption.setVisibility(View.VISIBLE);
            action.setText(permissionNeeded ? "Allow nearby devices" : "Check adapter");
            action.setEnabled(true);
            if (permissionNeeded) {
                setStatusText("Allow Nearby devices to connect to your OBD adapter. You can still inspect saved .kon/.cuf/.txt files offline.");
                return;
            }
            try {
                BluetoothManager bm = getSystemService(BluetoothManager.class);
                BluetoothAdapter adapter = bm == null ? null : bm.getAdapter();
                if (adapter == null || !adapter.isEnabled()) {
                    setStatusText("Turn on Bluetooth to connect to your OBD adapter, or inspect a saved file offline.");
                    action.setEnabled(false);
                    return;
                }
                BluetoothDevice previous = null;
                int index = picker.getSelectedItemPosition() - 1;
                if (index >= 0 && index < devices.size()) previous = devices.get(index);
                String savedAddr = prefs.getString(PREF_LAST_ADAPTER, "");
                devices.clear();
                List<String> labels = new ArrayList<>();
                labels.add("Choose your adapter  ▾");
                int savedIdx = -1;
                Set<BluetoothDevice> bonded = adapter.getBondedDevices();
                if (bonded != null) {
                    for (BluetoothDevice d : bonded) {
                        if (d.getType() == BluetoothDevice.DEVICE_TYPE_LE) continue;
                        String name = d.getName();
                        String address = d.getAddress();
                        String tail = (address != null && address.length() >= 5)
                                ? address.substring(address.length() - 5)
                                : (address == null ? "unknown" : address);
                        labels.add((name == null ? "Unnamed" : name) + "  ·  " + tail);
                        if (address != null && address.equalsIgnoreCase(savedAddr)) {
                            savedIdx = devices.size();
                        }
                        devices.add(d);
                    }
                }
                if (devices.isEmpty()) {
                    action.setEnabled(false);
                    setStatusText("No paired Classic devices. Pair the adapter in Bluetooth settings, or inspect a saved file offline.");
                    return;
                }
                ArrayAdapter<String> list = new ArrayAdapter<String>(this, android.R.layout.simple_spinner_item, labels) {
                    @Override public View getView(int position, View convertView, ViewGroup parent) {
                        TextView tv = (TextView) super.getView(position, convertView, parent);
                        tv.setTextColor(position == 0 ? theme.textSecondary : theme.textPrimary);
                        tv.setTextSize(14);
                        tv.setTypeface(position == 0 ? Typeface.DEFAULT : Typeface.DEFAULT_BOLD);
                        tv.setPadding(dp(12), dp(10), dp(12), dp(10));
                        return tv;
                    }
                    @Override public View getDropDownView(int position, View convertView, ViewGroup parent) {
                        TextView tv = (TextView) super.getDropDownView(position, convertView, parent);
                        tv.setBackgroundColor(theme.surface);
                        tv.setTextColor(position == 0 ? theme.textSecondary : theme.textPrimary);
                        tv.setTextSize(14);
                        tv.setPadding(dp(14), dp(12), dp(14), dp(12));
                        return tv;
                    }
                };
                list.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
                int targetIdx = previous != null ? devices.indexOf(previous) : savedIdx;
                final int desiredPos = targetIdx >= 0 ? targetIdx + 1 : 0;
                final int myGen = ++pickerSuppressGen;
                suppressPickerSave = true;
                pendingProgrammaticPos = desiredPos;
                picker.setAdapter(list);
                picker.setSelection(desiredPos, false);
                picker.post(() -> {
                    if (pickerSuppressGen == myGen) {
                        suppressPickerSave = false;
                        pendingProgrammaticPos = -1;
                    }
                });
                picker.setVisibility(View.VISIBLE);
                btReady = true;
                vehicleActions(true);
                if (preserveStatusBanner && !prevStatus.isEmpty()) {
                    setStatusText(prevStatus);
                } else if (summaryText.isEmpty() && !isSessionActive()) {
                    setStatusText(targetIdx >= 0
                            ? "Adapter selected. Ready for diagnostics or ETACS coding."
                            : "Select your OBD adapter to begin.");
                }
            } catch (SecurityException e) {
                action.setEnabled(false);
                setStatusText("Allow Nearby devices in app settings and reopen.");
            }
        } finally {
            // Re-render diagnostic cards whenever BT readiness transitions (hides/restores Clear DTC buttons, #43).
            if (btReady != wasBtReady) {
                renderReportView();
            }
        }
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] grants) {
        super.onRequestPermissionsResult(code, permissions, grants);
        if (code == 1) {
            refresh();
        } else if (code == REQ_TRIP_PERMS) {
            if (pendingTripStartAfterPerm) {
                pendingTripStartAfterPerm = false;
                boolean fine = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                        == PackageManager.PERMISSION_GRANTED;
                boolean coarse = checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION)
                        == PackageManager.PERMISSION_GRANTED;
                if (!fine && coarse) {
                    Toast.makeText(this,
                            "Approximate location only — recording OBD trip with coarse GPS (grant Precise location for street-level route heatmaps).",
                            Toast.LENGTH_LONG).show();
                } else if (!fine && !coarse) {
                    Toast.makeText(this,
                            "Location denied — recording OBD-only trip without GPS route.",
                            Toast.LENGTH_LONG).show();
                }
                // Populate paired devices if Activity recreated while system permission dialog was open (#199).
                if (!btReady || devices.isEmpty()) {
                    refresh();
                }
                launchTripRecorder();
            }
        }
    }

    private void vehicleActions(boolean visible) {
        boolean running = isSessionActive();
        secDiagRoot.setVisibility((visible && !running) ? View.VISIBLE : View.GONE);
        secEtacsRoot.setVisibility((visible && !running) ? View.VISIBLE : View.GONE);
        secToolsRoot.setVisibility(running ? View.GONE : View.VISIBLE);
        restoreTile.setVisibility((visible && !running) ? View.VISIBLE : View.GONE);
        inspectTile.setVisibility(running ? View.GONE : View.VISIBLE);
        if (tripsTile != null) tripsTile.setVisibility(running ? View.GONE : View.VISIBLE);
    }

    private String fullReportText() {
        return BackupDiff.formatReportExport(
                VERSION, started, reportStatus, summaryText,
                activeStandaloneComparison, activeTab == TAB_SUMMARY,
                editor.activeCapture, editor.stagedCustom, editor.stagedVariant);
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
        pendingExportFileName = "ETACS-" + partTag + "-" + date + suffix + ext;
        createDocument(pendingExportReq, "application/octet-stream", pendingExportFileName);
    }

    private boolean mirrorToLocalLibrary(String fileName, byte[] data) {
        return BackupLibrary.mirrorToDirectory(new File(getFilesDir(), "backups"), fileName, data);
    }

    private void showReportExportPicker(InspectionReport.Report insp) {
        if (insp == null || !canPresentDialog() || isSessionActive()) return;
        String title = insp.engineCodesOnly ? "Export Engine Codes Report"
                : (insp.healthOnly ? "Export Health Report" : "Export Inspection Report");
        String[] options = new String[]{
                "PDF document (.pdf) — standalone printable report",
                "HTML document (.html) — offline web & print view",
                "Markdown (.md) — GitHub, Obsidian & notes"
        };
        dialog().setTitle(title)
                .setItems(options, (d, which) -> {
                    if (isSessionActive()) return;
                    if (which == 0) exportInspectionPdf(insp);
                    else if (which == 1) exportInspectionHtml(insp);
                    else if (which == 2) exportInspectionMarkdown(insp);
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void exportInspectionPdf(InspectionReport.Report insp) {
        if (insp == null) return;
        byte[] pdfBytes = insp.pdfBytes();
        pendingBytes = pdfBytes;
        RetainedDiagnostics.writePendingPdf(getCacheDir(), pdfBytes, REQ_SAVE_PDF);
        pendingExportOriginal = false;
        pendingExportReq = REQ_SAVE_PDF;
        String date = new java.text.SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date());
        pendingExportFileName = insp.suggestedFileName(date, ".pdf");
        createDocument(REQ_SAVE_PDF, "application/pdf", pendingExportFileName);
    }

    private void exportInspectionHtml(InspectionReport.Report insp) {
        if (insp == null) return;
        byte[] htmlBytes = insp.htmlBytes();
        pendingBytes = htmlBytes;
        RetainedDiagnostics.writePendingHtml(getCacheDir(), htmlBytes, REQ_SAVE_HTML);
        pendingExportOriginal = false;
        pendingExportReq = REQ_SAVE_HTML;
        String date = new java.text.SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date());
        pendingExportFileName = insp.suggestedFileName(date, ".html");
        createDocument(REQ_SAVE_HTML, "text/html", pendingExportFileName);
    }

    private void exportInspectionMarkdown(InspectionReport.Report insp) {
        if (insp == null) return;
        byte[] mdBytes = insp.markdownBytes();
        pendingBytes = mdBytes;
        RetainedDiagnostics.writePendingMarkdown(getCacheDir(), mdBytes, REQ_SAVE_MD);
        pendingExportOriginal = false;
        pendingExportReq = REQ_SAVE_MD;
        String date = new java.text.SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date());
        pendingExportFileName = insp.suggestedFileName(date, ".md");
        createDocument(REQ_SAVE_MD, "text/markdown", pendingExportFileName);
    }

    private void showTripExportPicker(TripRecorder.TripSummary trip) {
        if (trip == null || !canPresentDialog() || isSessionActive()) return;
        final List<String> options = new ArrayList<>();
        final List<Runnable> actions = new ArrayList<>();
        if (trip.hasGpsTrack()) {
            options.add("All 5 Files Archive (.zip) — HTML, PDF, MD, CSV & GPX in one download");
        } else {
            options.add("All 4 Files Archive (.zip) — HTML, PDF, MD & CSV in one download");
        }
        actions.add(() -> exportTripBundleZip(trip));
        options.add(tripRoadMapEnabled && trip.hasGpsTrack()
                ? "Interactive HTML5 Trip Report (.html) — offline OSM map, heatmaps & charts"
                : "Interactive HTML5 Trip Report (.html) — map, heatmaps, charts & scrubber");
        actions.add(() -> exportTripHtml(trip));
        if (tripRoadMapEnabled && trip.hasGpsTrack()) {
            options.add("PDF Trip Report with Road Map (.pdf) — OSM streets, charts & sensor table");
            actions.add(() -> exportTripPdf(trip, true));
            options.add("Vector-Only PDF Trip Report (.pdf) — instant offline (no network)");
            actions.add(() -> exportTripPdf(trip, false));
        } else {
            options.add("Vector PDF Trip Report (.pdf) — route heatmaps, charts & sensor table");
            actions.add(() -> exportTripPdf(trip, false));
        }
        options.add("Markdown Trip Report (.md) — GitHub, Obsidian & notes");
        actions.add(() -> exportTripMarkdown(trip));
        options.add("Merged OBD + GPS CSV (.csv) — spreadsheet & analysis");
        actions.add(() -> exportTripCsv(trip));
        if (trip.hasGpsTrack()) {
            options.add("Standard GPX 1.1 Track (.gpx) — GPS route with OBD extensions");
            actions.add(() -> exportTripGpx(trip));
        }
        dialog().setTitle("Export Trip Report")
                .setItems(options.toArray(new String[0]), (d, which) -> {
                    if (isSessionActive() || which < 0 || which >= actions.size()) return;
                    actions.get(which).run();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void exportTripBundleZip(TripRecorder.TripSummary trip) {
        if (trip == null || !canPresentDialog() || isSessionActive()) return;
        final boolean useRoadMap = tripRoadMapEnabled && trip.hasGpsTrack();
        final int expectedFiles = trip.hasGpsTrack() ? 5 : 4;
        final String fileName = TripReport.suggestedBundleZipName(trip);
        setStatusText(useRoadMap
                ? "Packaging all " + expectedFiles + " trip report files (.zip) with road map…"
                : "Packaging all " + expectedFiles + " trip report files (.zip)…");
        final Context appCtx = getApplicationContext();
        final File bundleCache = RetainedDiagnostics.createPendingTripBundleZipFile(getCacheDir());
        final long exportId = RetainedDiagnostics.shared().beginPendingTripExport(
                RetainedDiagnostics.AsyncExportKind.BUNDLE_ZIP, trip.tripId, fileName, bundleCache);
        new Thread(() -> {
            try {
                PdfReportWriter.MapBackgroundImage bgMap = useRoadMap
                        ? OsmTileCache.buildPdfMapImage(appCtx, trip, true) : null;
                TripReport.BundleResult res = TripReport.writeBundleZip(trip, bgMap, bundleCache);
                String sizeLabel = res.zipBytes >= 1024L * 1024L
                        ? String.format(Locale.ROOT, "%.1f MB", res.zipBytes / (1024.0 * 1024.0))
                        : String.format(Locale.ROOT, "%.0f KB", Math.max(1.0, res.zipBytes / 1024.0));
                String readyStatus = "Ready (" + res.fileCount + " files · " + sizeLabel
                        + ") — choose where to save " + fileName + "…";
                if (!RetainedDiagnostics.shared().completePendingTripBundle(exportId, bundleCache, readyStatus)) {
                    RetainedDiagnostics.deleteFileQuietly(bundleCache);
                    return;
                }
                ui.post(() -> {
                    if (isFinishing() || isDestroyed() || !resumed || isSessionActive()) return;
                    launchPendingTripExportsIfReady();
                });
            } catch (IOException | RuntimeException e) {
                RetainedDiagnostics.shared().cancelPendingTripExport(exportId);
                RetainedDiagnostics.deleteFileQuietly(bundleCache);
                ui.post(() -> {
                    if (isFinishing() || isDestroyed() || isSessionActive()) return;
                    setStatusText("Failed to package trip report archive.");
                    Toast.makeText(this, "Could not package trip report archive: " + e.getMessage(),
                            Toast.LENGTH_LONG).show();
                });
            }
        }, "trip-report-bundle-zip").start();
    }

    private void exportTripHtml(TripRecorder.TripSummary trip) {
        if (trip == null || !canPresentDialog() || isSessionActive()) return;
        final String fileName = trip.suggestedFileName(".html");
        if (tripRoadMapEnabled && trip.hasGpsTrack()) {
            setStatusText("Preparing Interactive HTML5 Trip Report with offline OpenStreetMap…");
            final long exportId = RetainedDiagnostics.shared().beginPendingTripExport(
                    RetainedDiagnostics.AsyncExportKind.HTML, trip.tripId, fileName, null);
            final Context appCtx = getApplicationContext();
            new Thread(() -> {
                try {
                    PdfReportWriter.MapBackgroundImage bgMap = OsmTileCache.buildPdfMapImage(appCtx, trip, true);
                    byte[] bytes = TripReport.htmlBytes(trip, bgMap);
                    String readyStatus = bgMap != null && bgMap.isValid()
                            ? "Ready (with embedded offline OSM map) — choose where to save " + fileName + "…"
                            : "Ready — choose where to save " + fileName + "…";
                    if (!RetainedDiagnostics.shared().completePendingTripHtml(exportId, bytes, readyStatus)) {
                        if (bytes == null || bytes.length == 0) {
                            ui.post(() -> {
                                if (!isFinishing() && !isDestroyed() && !isSessionActive()) {
                                    setStatusText("Failed to prepare Interactive HTML5 Trip Report.");
                                }
                            });
                        }
                        return;
                    }
                    ui.post(() -> {
                        if (isFinishing() || isDestroyed() || !resumed || isSessionActive()) return;
                        launchPendingTripExportsIfReady();
                    });
                } catch (RuntimeException e) {
                    RetainedDiagnostics.shared().cancelPendingTripExport(exportId);
                    ui.post(() -> {
                        if (!isFinishing() && !isDestroyed() && !isSessionActive()) {
                            setStatusText("Failed to prepare Interactive HTML5 Trip Report.");
                            Toast.makeText(this, "Could not generate HTML trip report.", Toast.LENGTH_LONG).show();
                        }
                    });
                }
            }, "trip-html-map").start();
            return;
        }
        RetainedDiagnostics.shared().cancelAllPendingTripExports();
        byte[] bytes = TripReport.htmlBytes(trip);
        pendingBytes = bytes;
        RetainedDiagnostics.writePendingHtml(getCacheDir(), bytes, REQ_SAVE_HTML);
        pendingExportOriginal = false;
        pendingExportReq = REQ_SAVE_HTML;
        pendingExportFileName = fileName;
        createDocument(REQ_SAVE_HTML, "text/html", fileName);
    }

    private void exportTripPdf(TripRecorder.TripSummary trip, boolean includeRoadMap) {
        if (trip == null) return;
        final String fileName = trip.suggestedFileName(".pdf");
        if (includeRoadMap && tripRoadMapEnabled && trip.hasGpsTrack()) {
            setStatusText("Preparing PDF Trip Report with OpenStreetMap road map…");
            final long exportId = RetainedDiagnostics.shared().beginPendingPdfExport(trip.tripId, fileName);
            final Context appCtx = getApplicationContext();
            new Thread(() -> {
                try {
                    PdfReportWriter.MapBackgroundImage bgMap = OsmTileCache.buildPdfMapImage(appCtx, trip, true);
                    byte[] bytes = TripReport.pdfBytes(trip, bgMap);
                    if (!RetainedDiagnostics.shared().completePendingPdfExport(exportId, bytes)) {
                        if (bytes == null || bytes.length == 0) {
                            ui.post(() -> {
                                if (!isFinishing() && !isDestroyed() && !isSessionActive()) {
                                    setStatusText("Failed to prepare PDF Trip Report.");
                                }
                            });
                        }
                        return;
                    }
                    ui.post(() -> {
                        if (isFinishing() || isDestroyed() || !resumed || isSessionActive()) return;
                        launchPendingTripExportsIfReady();
                    });
                } catch (RuntimeException e) {
                    RetainedDiagnostics.shared().cancelPendingPdfExport(exportId);
                    ui.post(() -> {
                        if (!isFinishing() && !isDestroyed() && !isSessionActive()) {
                            setStatusText("Failed to prepare PDF Trip Report.");
                            Toast.makeText(this, "Could not generate PDF report.", Toast.LENGTH_LONG).show();
                        }
                    });
                }
            }, "trip-pdf-map").start();
            return;
        }
        RetainedDiagnostics.shared().cancelAllPendingTripExports();
        byte[] bytes = TripReport.pdfBytes(trip);
        pendingBytes = bytes;
        RetainedDiagnostics.writePendingPdf(getCacheDir(), bytes, REQ_SAVE_PDF);
        pendingExportOriginal = false;
        pendingExportReq = REQ_SAVE_PDF;
        pendingExportFileName = fileName;
        createDocument(REQ_SAVE_PDF, "application/pdf", pendingExportFileName);
    }

    private void launchPendingTripExportsIfReady() {
        if (launchPendingPdfExportIfReady()) return;
        RetainedDiagnostics.PendingTripExport ready = RetainedDiagnostics.shared().consumeReadyPendingTripExport();
        if (ready != null) {
            if (ready.kind == RetainedDiagnostics.AsyncExportKind.HTML) {
                pendingBytes = ready.payloadBytes;
                RetainedDiagnostics.writePendingHtml(getCacheDir(), ready.payloadBytes, REQ_SAVE_HTML);
                pendingExportOriginal = false;
                pendingExportReq = REQ_SAVE_HTML;
                pendingExportFileName = ready.fileName;
                if (!ready.readyStatus.isEmpty()) setStatusText(ready.readyStatus);
                createDocument(REQ_SAVE_HTML, "text/html", ready.fileName);
                return;
            }
            if (ready.kind == RetainedDiagnostics.AsyncExportKind.BUNDLE_ZIP) {
                if (pendingTripBundleZipFile != null && !pendingTripBundleZipFile.equals(ready.stagedFile)) {
                    RetainedDiagnostics.deleteFileQuietly(pendingTripBundleZipFile);
                }
                pendingTripBundleZipFile = ready.stagedFile;
                pendingBytes = null;
                pendingExportOriginal = false;
                pendingExportReq = REQ_SAVE_TRIP_BUNDLE_ZIP;
                pendingExportFileName = ready.fileName;
                if (!ready.readyStatus.isEmpty()) setStatusText(ready.readyStatus);
                createDocument(REQ_SAVE_TRIP_BUNDLE_ZIP, "application/zip", ready.fileName);
                return;
            }
        }
        if (!RetainedDiagnostics.shared().hasActiveAsyncTripExport() && status != null) {
            String curStatus = status.getText() != null ? status.getText().toString() : "";
            if (curStatus.startsWith("Packaging all ") || curStatus.startsWith("Preparing Interactive HTML5")
                    || curStatus.startsWith("Preparing PDF Trip Report")) {
                setStatusText("");
            }
        }
    }

    private boolean launchPendingPdfExportIfReady() {
        RetainedDiagnostics.PendingPdfExport ready = RetainedDiagnostics.shared().consumeReadyPendingPdfExport();
        if (ready == null || ready.pdfBytes == null || ready.pdfBytes.length == 0) return false;
        pendingBytes = ready.pdfBytes;
        RetainedDiagnostics.writePendingPdf(getCacheDir(), ready.pdfBytes, REQ_SAVE_PDF);
        pendingExportOriginal = false;
        pendingExportReq = REQ_SAVE_PDF;
        pendingExportFileName = ready.fileName;
        createDocument(REQ_SAVE_PDF, "application/pdf", pendingExportFileName);
        return true;
    }

    private void exportTripMarkdown(TripRecorder.TripSummary trip) {
        if (trip == null) return;
        RetainedDiagnostics.shared().cancelAllPendingTripExports();
        byte[] bytes = TripReport.markdownBytes(trip);
        pendingBytes = bytes;
        RetainedDiagnostics.writePendingMarkdown(getCacheDir(), bytes, REQ_SAVE_MD);
        pendingExportOriginal = false;
        pendingExportReq = REQ_SAVE_MD;
        pendingExportFileName = trip.suggestedFileName(".md");
        createDocument(REQ_SAVE_MD, "text/markdown", pendingExportFileName);
    }

    private void exportTripCsv(TripRecorder.TripSummary trip) {
        if (trip == null) return;
        RetainedDiagnostics.shared().cancelAllPendingTripExports();
        byte[] bytes = TripReport.csvBytes(trip);
        pendingBytes = bytes;
        RetainedDiagnostics.writePendingCsv(getCacheDir(), bytes, REQ_SAVE_CSV);
        pendingExportOriginal = false;
        pendingExportReq = REQ_SAVE_CSV;
        pendingExportFileName = trip.suggestedFileName(".csv");
        createDocument(REQ_SAVE_CSV, "text/csv", pendingExportFileName);
    }

    private void exportTripGpx(TripRecorder.TripSummary trip) {
        if (trip == null) return;
        RetainedDiagnostics.shared().cancelAllPendingTripExports();
        byte[] bytes = TripReport.gpxBytes(trip);
        pendingBytes = bytes;
        RetainedDiagnostics.writePendingGpx(getCacheDir(), bytes, REQ_SAVE_GPX);
        pendingExportOriginal = false;
        pendingExportReq = REQ_SAVE_GPX;
        pendingExportFileName = trip.suggestedFileName(".gpx");
        createDocument(REQ_SAVE_GPX, "application/gpx+xml", pendingExportFileName);
    }

    private void exportUnappliedCustomEdits(String vin, String part, byte[] customBytes) {
        if (customBytes == null || customBytes.length == 0) return;
        String partTag = (part == null || part.isEmpty()) ? "ETACS" : part;
        pendingBytes = CodingFile.encode(vin == null ? "" : vin, partTag, customBytes);
        RetainedDiagnostics.writePendingUnappliedCuf(getCacheDir(), pendingBytes, REQ_SAVE_STAGED_CUF);
        pendingExportOriginal = false;
        pendingExportReq = REQ_SAVE_STAGED_CUF;
        String date = new java.text.SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date());
        pendingExportFileName = "ETACS-" + partTag + "-" + date + "-staged.cuf";
        createDocument(REQ_SAVE_STAGED_CUF, "application/octet-stream", pendingExportFileName);
    }

    private byte[] rebuildExportBytes(int request, boolean wasOriginal) {
        if (request == REQ_SAVE_REPORT) {
            return summaryText.isEmpty() ? null : fullReportText().getBytes(StandardCharsets.UTF_8);
        }
        if (request == REQ_SAVE_CSV) {
            byte[] cached = RetainedDiagnostics.readPendingCsv(getCacheDir(), request);
            if (cached != null) return cached;
            if (activeTripSummary != null) return TripReport.csvBytes(activeTripSummary);
            if (activeLiveLog != null && activeLiveLog.rowCount() > 0) {
                return activeLiveLog.toCsvBytes();
            }
            return null;
        }
        if (request == REQ_SAVE_HTML) {
            byte[] cached = RetainedDiagnostics.readPendingHtml(getCacheDir(), request);
            if (cached != null) return cached;
            if (activeTripSummary != null) return TripReport.htmlBytes(activeTripSummary);
            if (activeInspection != null) return activeInspection.htmlBytes();
            if (activeHealthReport != null) {
                return InspectionReport.Report.forHealthScan(
                        VERSION, activeHealthReport, "", "", lastScanAdapterInfo).htmlBytes();
            }
            return null;
        }
        if (request == REQ_SAVE_PDF) {
            byte[] cached = RetainedDiagnostics.readPendingPdf(getCacheDir(), request);
            if (cached != null) return cached;
            if (activeTripSummary != null) return TripReport.pdfBytes(activeTripSummary);
            if (activeInspection != null) return activeInspection.pdfBytes();
            if (activeHealthReport != null) {
                return InspectionReport.Report.forHealthScan(
                        VERSION, activeHealthReport, "", "", lastScanAdapterInfo).pdfBytes();
            }
            return null;
        }
        if (request == REQ_SAVE_MD) {
            byte[] cached = RetainedDiagnostics.readPendingMarkdown(getCacheDir(), request);
            if (cached != null) return cached;
            if (activeTripSummary != null) return TripReport.markdownBytes(activeTripSummary);
            if (activeInspection != null) return activeInspection.markdownBytes();
            if (activeHealthReport != null) {
                return InspectionReport.Report.forHealthScan(
                        VERSION, activeHealthReport, "", "", lastScanAdapterInfo).markdownBytes();
            }
            return null;
        }
        if (request == REQ_SAVE_TRENDS_MD) {
            return RetainedDiagnostics.readPendingTrendsMarkdown(getCacheDir(), request);
        }
        if (request == REQ_SAVE_GPX) {
            byte[] cached = RetainedDiagnostics.readPendingGpx(getCacheDir(), request);
            if (cached != null) return cached;
            if (activeTripSummary != null) return TripReport.gpxBytes(activeTripSummary);
            return null;
        }
        if (request == REQ_SAVE_ENHANCED_TXT) {
            byte[] cached = RetainedDiagnostics.readPendingText(getCacheDir(), request);
            if (cached != null) return cached;
            if (activeEnhancedEngine != null) return activeEnhancedEngine.text.getBytes(StandardCharsets.UTF_8);
            if (activeEtacsLive != null) return activeEtacsLive.text.getBytes(StandardCharsets.UTF_8);
            return null;
        }
        if (request == REQ_SAVE_STAGED_CUF) {
            return RetainedDiagnostics.readPendingUnappliedCuf(getCacheDir(), request);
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
            pendingExportFileName = "";
            if (reqCode == REQ_SAVE_CSV) RetainedDiagnostics.clearPendingCsv(getCacheDir());
            if (reqCode == REQ_SAVE_STAGED_CUF) RetainedDiagnostics.clearPendingUnappliedCuf(getCacheDir());
            if (reqCode == REQ_SAVE_HTML) RetainedDiagnostics.clearPendingHtml(getCacheDir());
            if (reqCode == REQ_SAVE_PDF) RetainedDiagnostics.clearPendingPdf(getCacheDir());
            if (reqCode == REQ_SAVE_MD) RetainedDiagnostics.clearPendingMarkdown(getCacheDir());
            if (reqCode == REQ_SAVE_TRENDS_MD) RetainedDiagnostics.clearPendingTrendsMarkdown(getCacheDir());
            if (reqCode == REQ_SAVE_GPX) RetainedDiagnostics.clearPendingGpx(getCacheDir());
            if (reqCode == REQ_SAVE_ENHANCED_TXT) RetainedDiagnostics.clearPendingText(getCacheDir());
            if (reqCode == REQ_SAVE_VAULT_ZIP) {
                RetainedDiagnostics.deleteFileQuietly(pendingVaultZipFile);
                pendingVaultZipFile = null;
            }
            if (reqCode == REQ_SAVE_TRIP_BUNDLE_ZIP) {
                RetainedDiagnostics.deleteFileQuietly(pendingTripBundleZipFile);
                pendingTripBundleZipFile = null;
            }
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
        return readAllBytes(this, uri, maxBytes);
    }

    private static byte[] readAllBytes(Context ctx, Uri uri, int maxBytes) throws IOException {
        try (InputStream in = ctx.getContentResolver().openInputStream(uri)) {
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
        // Only consume in-memory export bytes when they belong to this exact request code (#164).
        byte[] exportData = (pendingExportReq == request) ? pendingBytes : null;
        boolean wasOriginal = pendingExportOriginal && (pendingExportReq == request || pendingExportReq == 0);
        String exportName = (pendingExportReq == request) ? pendingExportFileName : "";
        pendingBytes = null;
        pendingExportOriginal = false;
        pendingExportReq = 0;
        pendingExportFileName = "";
        // Claim ownership of the exact per-operation staged ZIP file synchronously so a newer export cannot be deleted (#181).
        final File ownedZipCache;
        if (request == REQ_SAVE_VAULT_ZIP) {
            ownedZipCache = pendingVaultZipFile;
            pendingVaultZipFile = null;
        } else if (request == REQ_SAVE_TRIP_BUNDLE_ZIP) {
            ownedZipCache = pendingTripBundleZipFile;
            pendingTripBundleZipFile = null;
        } else {
            ownedZipCache = null;
        }
        if (result != RESULT_OK || data == null || data.getData() == null) {
            if (request == REQ_SAVE_CSV) RetainedDiagnostics.clearPendingCsv(getCacheDir());
            if (request == REQ_SAVE_STAGED_CUF) RetainedDiagnostics.clearPendingUnappliedCuf(getCacheDir());
            if (request == REQ_SAVE_HTML) RetainedDiagnostics.clearPendingHtml(getCacheDir());
            if (request == REQ_SAVE_PDF) RetainedDiagnostics.clearPendingPdf(getCacheDir());
            if (request == REQ_SAVE_MD) RetainedDiagnostics.clearPendingMarkdown(getCacheDir());
            if (request == REQ_SAVE_TRENDS_MD) RetainedDiagnostics.clearPendingTrendsMarkdown(getCacheDir());
            if (request == REQ_SAVE_GPX) RetainedDiagnostics.clearPendingGpx(getCacheDir());
            if (request == REQ_SAVE_ENHANCED_TXT) RetainedDiagnostics.clearPendingText(getCacheDir());
            if (ownedZipCache != null) RetainedDiagnostics.deleteFileQuietly(ownedZipCache);
            return;
        }
        boolean isSaveReq = request == REQ_SAVE_REPORT || request == REQ_SAVE_KON
                || request == REQ_SAVE_CUF || request == REQ_SAVE_STAGED_CUF
                || request == REQ_SAVE_CSV || request == REQ_SAVE_HTML
                || request == REQ_SAVE_PDF || request == REQ_SAVE_MD
                || request == REQ_SAVE_TRENDS_MD || request == REQ_SAVE_GPX
                || request == REQ_SAVE_ENHANCED_TXT || request == REQ_SAVE_VAULT_ZIP
                || request == REQ_SAVE_TRIP_BUNDLE_ZIP;
        boolean isStreamedZip = request == REQ_SAVE_VAULT_ZIP || request == REQ_SAVE_TRIP_BUNDLE_ZIP;
        if (isSaveReq && !isStreamedZip && exportData == null) {
            exportData = rebuildExportBytes(request, wasOriginal);
            if (exportData == null) {
                Toast.makeText(this, "Could not save file: session data expired. Please retry.", Toast.LENGTH_LONG).show();
                return;
            }
        }
        final byte[] bytesToWrite = exportData;
        final boolean originalSaved = wasOriginal;
        final String suggestedName = exportName;
        Uri uri = data.getData();
        String currentSummary = summaryText;
        Etacs.Capture currentCap = editor.activeCapture;
        if (isStreamedZip && ownedZipCache != null) {
            // #245: Protect actively streaming ZIP from concurrent clearDiagnosticResults() / onDestroy() cleanup.
            RetainedDiagnostics.retainActiveStreamingZip(ownedZipCache);
        }
        new Thread(() -> {
            try {
                if (isSaveReq) {
                    if (isStreamedZip) {
                        // Stream directly from this operation's owned cache file to SAF OutputStream (#163, #181).
                        if (ownedZipCache == null || !ownedZipCache.isFile() || ownedZipCache.length() == 0) {
                            notifyUser("Could not save archive: session file expired. Please retry.");
                            return;
                        }
                        try (InputStream zin = new FileInputStream(ownedZipCache);
                             OutputStream out = getContentResolver().openOutputStream(uri, "wt")) {
                            if (out == null) throw new IOException();
                            byte[] buf = new byte[8192];
                            int n;
                            while ((n = zin.read(buf)) != -1) {
                                out.write(buf, 0, n);
                            }
                            out.flush();
                        }
                        if (request == REQ_SAVE_TRIP_BUNDLE_ZIP) {
                            ui.post(() -> {
                                if (!isFinishing() && !isDestroyed() && !isSessionActive()) {
                                    setStatusText("Saved compressed Trip Report archive (.zip).");
                                }
                            });
                            notifyUser("Trip Report archive (.zip) saved");
                        } else {
                            notifyUser("Trip Vault backup (.zip) saved");
                        }
                        return;
                    }
                    try (OutputStream out = getContentResolver().openOutputStream(uri, "wt")) {
                        if (out == null) throw new IOException();
                        out.write(bytesToWrite);
                    }
                    boolean indexed = false;
                    if (request == REQ_SAVE_KON || request == REQ_SAVE_CUF || request == REQ_SAVE_STAGED_CUF) {
                        String libName = queryDisplayName(uri);
                        if (libName == null || libName.isEmpty()) libName = suggestedName;
                        indexed = mirrorToLocalLibrary(libName, bytesToWrite);
                        if (request == REQ_SAVE_STAGED_CUF) {
                            RetainedDiagnostics.clearPendingUnappliedCuf(getCacheDir());
                        }
                    } else if (request == REQ_SAVE_CSV) {
                        RetainedDiagnostics.clearPendingCsv(getCacheDir());
                    } else if (request == REQ_SAVE_HTML) {
                        RetainedDiagnostics.clearPendingHtml(getCacheDir());
                    } else if (request == REQ_SAVE_PDF) {
                        RetainedDiagnostics.clearPendingPdf(getCacheDir());
                    } else if (request == REQ_SAVE_MD) {
                        RetainedDiagnostics.clearPendingMarkdown(getCacheDir());
                    } else if (request == REQ_SAVE_TRENDS_MD) {
                        RetainedDiagnostics.clearPendingTrendsMarkdown(getCacheDir());
                    } else if (request == REQ_SAVE_GPX) {
                        RetainedDiagnostics.clearPendingGpx(getCacheDir());
                    } else if (request == REQ_SAVE_ENHANCED_TXT) {
                        RetainedDiagnostics.clearPendingText(getCacheDir());
                    }
                    ui.post(() -> {
                        if (editor.activeCapture == currentCap) {
                            if (request == REQ_SAVE_KON && originalSaved) editor.exportedKon = true;
                            if (request == REQ_SAVE_CUF && originalSaved) editor.exportedCuf = true;
                        }
                        renderReportView();
                    });
                    String what = request == REQ_SAVE_KON
                            ? (originalSaved
                                    ? (indexed ? "Original Variant backup (.kon) saved & indexed"
                                            : "Original Variant backup (.kon) saved (library indexing failed)")
                                    : (indexed ? "Edited Variant (.kon) exported & indexed"
                                            : "Edited Variant (.kon) exported (library indexing failed)"))
                            : request == REQ_SAVE_CUF
                            ? (originalSaved
                                    ? (indexed ? "Original Custom backup (.cuf) saved & indexed"
                                            : "Original Custom backup (.cuf) saved (library indexing failed)")
                                    : (indexed ? "Edited Custom (.cuf) exported & indexed"
                                            : "Edited Custom (.cuf) exported (library indexing failed)"))
                            : request == REQ_SAVE_STAGED_CUF
                            ? (indexed ? "Staged Custom edits (.cuf) exported & indexed"
                                    : "Staged Custom edits (.cuf) exported (library indexing failed)")
                            : request == REQ_SAVE_CSV
                            ? "CSV telemetry saved"
                            : request == REQ_SAVE_PDF
                            ? "PDF report saved"
                            : request == REQ_SAVE_HTML
                            ? "HTML report saved"
                            : request == REQ_SAVE_MD
                            ? "Markdown report saved"
                            : request == REQ_SAVE_TRENDS_MD
                            ? "Trip trends & DPF report (.md) saved"
                            : request == REQ_SAVE_GPX
                            ? "GPX track saved"
                            : request == REQ_SAVE_ENHANCED_TXT
                            ? "Mode 21 capture (.txt) saved"
                            : "Report saved";
                    notifyUser(what);
                } else if (request == REQ_IMPORT_VAULT_ZIP) {
                    TripVaultArchive.ImportResult imp;
                    try (InputStream in = getContentResolver().openInputStream(uri)) {
                        if (in == null) throw new IOException("Could not open archive.");
                        imp = TripVaultArchive.importZip(in, tripsDir());
                    } catch (IOException | RuntimeException e) {
                        ui.post(() -> {
                            if (isFinishing() || isDestroyed()) return;
                            if (!isSessionActive()) setStatusText("Trip Vault import failed.");
                            Toast.makeText(this, "Could not import Trip Vault backup (.zip): choose a valid Diamond Controller backup archive.",
                                    Toast.LENGTH_LONG).show();
                        });
                        return;
                    }
                    final TripVaultArchive.ImportResult finalImp = imp;
                    ui.post(() -> {
                        if (isFinishing() || isDestroyed()) return;
                        if (!isSessionActive()) {
                            setStatusText("Trip Vault import: " + finalImp.summary);
                        }
                        Toast.makeText(this, finalImp.summary, Toast.LENGTH_LONG).show();
                    });
                } else if (request == REQ_LOAD_FILE) {
                    String name = queryDisplayName(uri);
                    byte[] raw = readAllBytes(uri, 65536);
                    Etacs.Capture loaded = CustomComparison.loadSavedFile(raw, name);
                    String text = formatLoadedFileSummary(loaded, name);
                    ui.post(() -> {
                        if (isSessionActive() || isFinishing() || isDestroyed()) return;
                        started = VehicleCheck.timestamp();
                        reportStatus = loaded.integrityValid ? "Loaded offline file." : "Loaded damaged file (inspection only).";
                        clearDiagnosticResults();
                        loadCaptureIntoEditor(loaded, false, true);
                        summaryText = text;
                        activeTab = loaded.hasCustom() ? TAB_CUSTOM : TAB_VARIANT;
                        filterBox.setText("");
                        modifiedOnlyBox.setChecked(false);
                        setStatusText("Loaded " + (name == null ? "file" : name)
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
                        if (!canPresentDialog() || isSessionActive()) return;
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
                            activeStandaloneComparison = "";
                            summaryText = diffText;
                            activeTab = TAB_SUMMARY;
                            renderReportView();
                        }
                    });
                }
            } catch (IOException | RuntimeException e) {
                if (isSaveReq) {
                    notifyUser("Could not save file. Try another location.");
                } else {
                    notifyUser("Choose a valid .kon, .cuf, or Diamond Controller report file.");
                }
            } finally {
                if (request == REQ_SAVE_STAGED_CUF) RetainedDiagnostics.clearPendingUnappliedCuf(getCacheDir());
                else if (request == REQ_SAVE_CSV) RetainedDiagnostics.clearPendingCsv(getCacheDir());
                else if (request == REQ_SAVE_HTML) RetainedDiagnostics.clearPendingHtml(getCacheDir());
                else if (request == REQ_SAVE_PDF) RetainedDiagnostics.clearPendingPdf(getCacheDir());
                else if (request == REQ_SAVE_MD) RetainedDiagnostics.clearPendingMarkdown(getCacheDir());
                else if (request == REQ_SAVE_TRENDS_MD) RetainedDiagnostics.clearPendingTrendsMarkdown(getCacheDir());
                else if (request == REQ_SAVE_GPX) RetainedDiagnostics.clearPendingGpx(getCacheDir());
                else if (request == REQ_SAVE_ENHANCED_TXT) RetainedDiagnostics.clearPendingText(getCacheDir());
                if (ownedZipCache != null) {
                    RetainedDiagnostics.releaseActiveStreamingZip(ownedZipCache);
                    RetainedDiagnostics.deleteFileQuietly(ownedZipCache);
                }
            }
        }, "report-file").start();
    }

    private static String formatLoadedFileSummary(Etacs.Capture loaded, String name) {
        StringBuilder summary = new StringBuilder();
        summary.append(loaded.sourceLabel);
        if (name != null && !name.isEmpty()) summary.append("\nFile · ").append(name);
        if (!loaded.integrityValid) {
            summary.append("\nIntegrity · FAILED (inspection only — do not restore)");
        }
        if (!loaded.part.isEmpty()) summary.append("\nETACS part · ").append(loaded.part);
        if (!loaded.software.isEmpty()) summary.append("\nSoftware part · ").append(loaded.software);
        if (loaded.diagVersion >= 0) summary.append("\nDiagnostic version · ").append(loaded.diagVersion);
        if (loaded.hasVariant()) {
            String hex = EtacsCatalog.toHex(loaded.variantData);
            summary.append("\n\nVariant data · ").append(loaded.variantData.length)
                   .append(loaded.integrityValid
                           ? " bytes (CRC " + CodingFile.crc16(hex) + ")\n"
                           : " bytes (CRC unverified — damaged source)\n")
                   .append(hex);
        }
        if (loaded.hasCustom()) {
            String hex = EtacsCatalog.toHex(loaded.customData);
            summary.append("\n\nAuto fold mirror · ").append(EtacsCatalog.decodeMirrorSetting(loaded.customData))
                   .append("\nCustom data · ").append(loaded.customData.length)
                   .append(loaded.integrityValid
                           ? " bytes (CRC " + CodingFile.crc16(hex) + ")\n"
                           : " bytes (CRC unverified — damaged source)\n")
                   .append(hex);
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
            setStatusText("Wait for the active session to finish first.");
            return;
        }
        if (!canPresentDialog()) return;
        if (picker.getSelectedItemPosition() <= 0) {
            setStatusText("Choose your OBD adapter first.");
            return;
        }
        boolean full = mode == Mode.ETACS_FULL;
        dialog()
                .setTitle(full ? "Read ETACS Variant + Custom" : "Identify ETACS")
                .setMessage("Park with the parking brake on, ignition ON and engine off. Keep the car stationary.\n\n"
                        + (full ? "Opens diagnostic session 10 92, confirms the 8637A640–8637A647 profile, reads Variant (21 B0) and Custom (21 B2) twice each, checks ETACS DTCs, and opens the interactive editor. No settings will change until you explicitly write."
                        : "Read the module and software identifiers only. No settings will change."))
                .setNegativeButton("Cancel", null)
                .setPositiveButton(full ? "Read ETACS" : "Read ID", (d, which) -> startSession(mode, null))
                .show();
    }

    private static boolean isLiveMode(Mode mode) {
        return mode == Mode.LIVE || mode == Mode.LIVE_EXTENDED || mode == Mode.LIVE_DIESEL || mode == Mode.LIVE_CUSTOM;
    }

    private void confirmHealthScan() {
        if (isSessionActive()) {
            setStatusText("Wait for the active session to finish first.");
            return;
        }
        if (!canPresentDialog()) return;
        if (picker.getSelectedItemPosition() <= 0) {
            setStatusText("Choose your OBD adapter first.");
            return;
        }
        dialog()
                .setTitle("Scan all ECUs (read-only)")
                .setMessage("Park with the parking brake on, ignition ON and engine OFF (0 RPM / 0 km/h).\n\n"
                        + "Reads Engine OBD-II codes (Mode 03 / 07 / 0A) and probes up to 10 Mitsubishi CAN modules "
                        + "(ETACS, Combination Meter, ABS/ASC, 4WD, KOS/Immo, EPS, OSS, AS&G, SAS, Transmission).\n\n"
                        + "Strictly read-only — no coding is modified and no trouble codes are cleared.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Start scan", (d, which) -> startSession(Mode.HEALTH_SCAN, null))
                .show();
    }

    private void confirmInspectionReport() {
        if (isSessionActive()) {
            setStatusText("Wait for the active session to finish first.");
            return;
        }
        if (!canPresentDialog()) return;
        if (picker.getSelectedItemPosition() <= 0) {
            setStatusText("Choose your OBD adapter first.");
            return;
        }
        dialog()
                .setTitle("Complete Vehicle Inspection Report")
                .setMessage("Park safely with parking brake ON, ignition ON, and engine OFF (0 RPM / 0 km/h).\n\n"
                        + "Runs a 4-step strictly read-only inspection:\n"
                        + "1. Engine Sensor Snapshot\n"
                        + "2. Emissions Readiness & Freeze Frame\n"
                        + "3. Mode 09 ECU Info (masked VIN, CALID, CVN, IPT)\n"
                        + "4. Multi-ECU Health Scan (Engine + 10 CAN modules)\n\n"
                        + "Compiles a complete offline workshop report exportable as PDF, HTML, Markdown, or plain text.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Run inspection", (d, w) -> startSession(Mode.INSPECTION_REPORT, null))
                .show();
    }

    private void confirmReadinessAssist() {
        if (isSessionActive()) {
            setStatusText("Wait for the active session to finish first.");
            return;
        }
        if (!canPresentDialog()) return;
        if (picker.getSelectedItemPosition() <= 0) {
            setStatusText("Choose your OBD adapter first.");
            return;
        }
        dialog()
                .setTitle("Emissions Drive-Cycle & Readiness Assistant")
                .setMessage("Continuously polls Mode 01 01 emissions readiness monitors alongside warm-ups / distance since DTC clear and live coolant, speed, and RPM.\n\n"
                        + "Highlights monitors as they flip from Incomplete → Ready and shows drive-cycle tips for remaining monitors. Strictly read-only.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Start assistant", (d, w) -> startSession(Mode.READINESS_ASSIST, null))
                .show();
    }

    private void confirmAdapterBench() {
        if (isSessionActive()) {
            setStatusText("Wait for the active session to finish first.");
            return;
        }
        if (!canPresentDialog()) return;
        if (picker.getSelectedItemPosition() <= 0) {
            setStatusText("Choose your OBD adapter first.");
            return;
        }
        dialog()
                .setTitle("ELM327 Capability & Latency Profiler")
                .setMessage("Tests local ELM327 AT commands (ATAL, ATST, ATSH, ATCRA, ATCAF0/1, ATR0/1, ATFC flow control) and measures command latency in milliseconds.\n\n"
                        + "Grades whether your adapter supports Diagnostics only or Safe ETACS Writing. Sends ZERO frames onto the vehicle CAN bus.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Run bench test", (d, w) -> startSession(Mode.ADAPTER_BENCH, null))
                .show();
    }

    private void chooseLivePreset() {
        if (isSessionActive()) {
            setStatusText("Wait for the active session to finish first.");
            return;
        }
        if (!canPresentDialog()) return;
        if (picker.getSelectedItemPosition() <= 0) {
            setStatusText("Choose your OBD adapter first.");
            return;
        }
        String[] presets = {
                "Core (4 PIDs · fast) — Voltage, RPM, Coolant, Speed (Sparklines + CSV)",
                "1.8L DI-DC Diesel & Turbo (11 PIDs) — Boost, Fuel Rail, EGR + Error, Cat/DPF, Threshold Alerts",
                "Extended Engine / Diesel (11 PIDs + Boost) — Load, MAP, Baro, Boost, Intake, Rail, EGR, Cat/DPF",
                "Custom watchlist (pick PIDs for faster rate)…"
        };
        dialog()
                .setTitle("Choose live data preset")
                .setItems(presets, (d, which) -> {
                    if (isSessionActive()) return;
                    if (which == 0) startSession(Mode.LIVE, null);
                    else if (which == 1) startSession(Mode.LIVE_DIESEL, null);
                    else if (which == 2) startSession(Mode.LIVE_EXTENDED, null);
                    else showCustomPidPicker();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void showCustomPidPicker() {
        if (!canPresentDialog() || isSessionActive()) return;
        Parameter[] pool = VehicleCheck.LIVE_CUSTOM_POOL;
        String savedCsv = prefs.getString(PREF_CUSTOM_PIDS, "RPM,COOLANT,INTAKE_PRESSURE,BAROMETER");
        Set<String> savedSet = new HashSet<>();
        for (String tok : savedCsv.split(",")) {
            if (!tok.trim().isEmpty()) savedSet.add(tok.trim());
        }
        String[] labels = new String[pool.length];
        boolean[] checked = new boolean[pool.length];
        for (int i = 0; i < pool.length; i++) {
            labels[i] = pool[i].label + " (" + pool[i].query + ")";
            checked[i] = savedSet.contains(pool[i].name());
        }
        dialog()
                .setTitle("Custom live PID watchlist (select MAP + Baro for Boost)")
                .setMultiChoiceItems(labels, checked, (d, which, isChecked) -> checked[which] = isChecked)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Start live", (d, w) -> {
                    if (isSessionActive()) return;
                    List<Parameter> chosen = new ArrayList<>();
                    StringBuilder save = new StringBuilder();
                    for (int i = 0; i < pool.length; i++) {
                        if (checked[i]) {
                            chosen.add(pool[i]);
                            if (save.length() > 0) save.append(',');
                            save.append(pool[i].name());
                        }
                    }
                    if (chosen.isEmpty()) {
                        Toast.makeText(this, "Choose at least one sensor.", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    prefs.edit().putString(PREF_CUSTOM_PIDS, save.toString()).apply();
                    selectedCustomPids = chosen;
                    startSession(Mode.LIVE_CUSTOM, null);
                })
                .show();
    }

    private void confirmBatteryTest() {
        if (isSessionActive()) {
            setStatusText("Wait for the active session to finish first.");
            return;
        }
        if (!canPresentDialog()) return;
        if (picker.getSelectedItemPosition() <= 0) {
            setStatusText("Choose your OBD adapter first.");
            return;
        }
        dialog()
                .setTitle("Battery, Cranking & Alternator Test")
                .setMessage("Park safely in Neutral/Park with parking brake ON and ignition ON (engine OFF).\n\n"
                        + "1. Start the test and wait ~3 seconds to capture resting voltage.\n"
                        + "2. Start the engine to measure starter cranking voltage dip.\n"
                        + "3. Let the engine idle for ~5 seconds to verify alternator charging output, then tap Stop test (or wait 30 s).")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Start test", (d, w) -> startSession(Mode.BATTERY_TEST, null))
                .show();
    }

    private void confirmClearModuleDtcs(MultiEcuScan.ModuleResult mod) {
        if (mod == null || isSessionActive() || !canPresentDialog()) return;
        if (picker.getSelectedItemPosition() <= 0) {
            setStatusText("Choose your OBD adapter first.");
            return;
        }
        boolean isEngine = mod.isEngineObd();
        String msg = isEngine
                ? "Park safely with ignition ON and engine OFF (0 RPM / 0 km/h).\n\n"
                + "Sends OBD-II Mode 04 to clear Engine ECU trouble codes and immediately re-reads Mode 03 / 07 / 0A.\n\n"
                + "Warning: Clearing Engine DTCs turns off the MIL, erases freeze-frame data, and resets emissions readiness monitors to Incomplete until drive cycles complete."
                : "Park safely with ignition ON and engine OFF (0 RPM / 0 km/h).\n\n"
                + "Sends " + (mod.isUds() ? "UDS ClearDiagnosticInformation (14 FF FF FF)" : "KWP2000 ClearDTC (14 FF 00)")
                + " to " + mod.name + " (" + mod.txId + " → " + mod.rxId + ") and immediately re-reads trouble codes to verify.";
        VehicleCheck.ClearRequest req = new VehicleCheck.ClearRequest(
                mod.name, mod.txId, mod.rxId, isEngine, mod.isUds());
        dialog()
                .setTitle("Clear " + mod.name + " trouble codes?")
                .setMessage(msg)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Clear DTCs", (d, w) -> startSession(Mode.CLEAR_MODULE_DTCS, null, req))
                .show();
    }

    private void confirmClearEtacsDtcs() {
        if (isSessionActive()) {
            setStatusText("Wait for the active session to finish first.");
            return;
        }
        if (!canPresentDialog()) return;
        if (picker.getSelectedItemPosition() <= 0) {
            setStatusText("Choose your OBD adapter first.");
            return;
        }
        dialog()
                .setTitle("Clear ETACS trouble codes")
                .setMessage("Park safely with ignition ON and engine off.\n\nThis sends KWP2000 ClearDTC (14 FF 00) to ETACS (620 → 504) and immediately re-reads stored ETACS DTCs.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Clear DTCs", (d, which) -> startSession(Mode.CLEAR_ETACS_DTCS, null))
                .show();
    }

    private File tripsDir() {
        return new File(getFilesDir(), "trips");
    }

    private void confirmTripRecorder() {
        if (isSessionActive()) {
            setStatusText("Wait for the active session to finish first.");
            return;
        }
        if (!canPresentDialog()) return;
        if (picker.getSelectedItemPosition() <= 0) {
            setStatusText("Choose your OBD adapter first.");
            return;
        }
        TripRecorder.TripSummary pendingUnsaved = RetainedDiagnostics.shared().unsavedTripRecovery();
        if (pendingUnsaved != null) {
            dialog()
                    .setTitle("Unsaved trip still in memory")
                    .setMessage("Your previous trip (" + pendingUnsaved.headline() + ", " + pendingUnsaved.totalSamples
                            + " samples) has not been saved to Trip Vault yet.\n\nRetry saving or export it first, or continue recording (your unsaved copy remains available in the recovery banner until saved or discarded).")
                    .setNegativeButton("Cancel", null)
                    .setNeutralButton("Retry save now", (d, w) -> retrySaveTripToVault(pendingUnsaved))
                    .setPositiveButton("Continue anyway", (d, w) -> showTripStartDialog())
                    .show();
            return;
        }
        showTripStartDialog();
    }

    private void showTripStartDialog() {
        if (isSessionActive() || !canPresentDialog()) return;
        selectedTripProfileKey = "";
        final List<String> knownProfiles = knownStableProfileKeys();
        String msg = "Start after turning ignition ON (or engine running).\n\n"
                + "• Auto-discovers & records all supported OBD-II Mode 01 sensors continuously.\n"
                + "• Fuses phone GPS route, altitude & speed for heatmaps and speedometer offset.\n"
                + "• Runs in a background service when permitted so you can lock the screen or use navigation.\n"
                + "• Auto-stops & saves 10 seconds after ignition OFF (safe through Auto Stop & Go at traffic lights), or whenever you tap Stop & Save.\n"
                + "• Vehicle label defaults to neutral \"OBD Vehicle\" unless you explicitly tag a profile below (nicknames stay local and are not exported).";
        AlertDialog.Builder dlg = dialog()
                .setTitle("Continuous Trip Recorder (OBD + GPS)")
                .setMessage(msg)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Start (OBD Vehicle)", (d, w) -> {
                    selectedTripProfileKey = "";
                    requestTripPermissionsAndLaunch();
                });
        if (!knownProfiles.isEmpty()) {
            dlg.setNeutralButton("Tag vehicle profile…", (d, w) -> pickTripProfileAndLaunch(knownProfiles));
        }
        dlg.show();
    }

    private void pickTripProfileAndLaunch(List<String> knownProfiles) {
        if (isSessionActive() || !canPresentDialog()) return;
        String[] labels = new String[knownProfiles.size() + 1];
        labels[0] = "Unassigned (OBD Vehicle)";
        for (int i = 0; i < knownProfiles.size(); i++) {
            String key = knownProfiles.get(i);
            labels[i + 1] = TripRecorder.formatVehicleDisplayLabel(key, "", vehicleNickname(key));
        }
        dialog()
                .setTitle("Tag vehicle profile for this trip")
                .setItems(labels, (d, which) -> {
                    selectedTripProfileKey = (which <= 0 || which - 1 >= knownProfiles.size())
                            ? "" : knownProfiles.get(which - 1);
                    requestTripPermissionsAndLaunch();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void requestTripPermissionsAndLaunch() {
        if (isSessionActive()) return;
        boolean hasFine = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
        boolean hasCoarse = checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
        boolean needNotif = Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED;

        // When upgrading from approximate-only access on Android 12+, ask whether to upgrade and request
        // BOTH COARSE and FINE together per Android runtime location guidance (#138).
        if (!hasFine && hasCoarse && canPresentDialog()) {
            dialog()
                    .setTitle("Location precision")
                    .setMessage("Diamond Controller currently has Approximate location access.\n\nUpgrade to Precise GPS for street-level route heatmaps, or keep Approximate location for this trip.")
                    .setNegativeButton("Cancel", null)
                    .setNeutralButton("Keep Approximate", (d, w) -> requestTripPerms(hasFine, hasCoarse, false, needNotif))
                    .setPositiveButton("Upgrade to Precise", (d, w) -> requestTripPerms(hasFine, hasCoarse, true, needNotif))
                    .show();
            return;
        }
        requestTripPerms(hasFine, hasCoarse, false, needNotif);
    }

    private void requestTripPerms(boolean hasFine, boolean hasCoarse, boolean upgradeToPrecise, boolean needNotif) {
        List<String> needed = TripSessionHost.buildTripPermissionRequest(
                hasFine, hasCoarse, upgradeToPrecise, needNotif);
        if (!needed.isEmpty()) {
            pendingTripStartAfterPerm = true;
            requestPermissions(needed.toArray(new String[0]), REQ_TRIP_PERMS);
            return;
        }
        launchTripRecorder();
    }

    private void launchTripRecorder() {
        if (isSessionActive()) {
            setStatusText("Wait for the active session to finish first.");
            return;
        }
        if (permissionNeeded) {
            requestPermissions(new String[]{PERMISSION}, 1);
            return;
        }
        int index = picker.getSelectedItemPosition() - 1;
        if (index < 0 || index >= devices.size()) {
            setStatusText("Choose your OBD adapter first.");
            return;
        }
        BluetoothDevice device = devices.get(index);
        String profileKey = TripRecorder.resolveTripProfile(selectedTripProfileKey, "");
        selectedTripProfileKey = "";

        started = VehicleCheck.timestamp();
        reportStatus = "";
        summaryText = "";
        libraryScanToken++;
        loadCaptureIntoEditor(null, false, true);
        clearDiagnosticResults();
        activeTripMetric = "Vehicle speed";
        filterBox.setText("");
        modifiedOnlyBox.setChecked(false);

        TripSessionHost.shared().setMonotonicClock(SystemClock::elapsedRealtime);
        boolean launched = TripSessionHost.shared().start(
                new BluetoothWriteTransport(device),
                tripsDir(),
                profileKey,
                "",
                tripListener);
        if (!launched) {
            setStatusText("Trip recording is already running.");
            return;
        }
        try {
            TripRecorderService.startRecordingService(this);
        } catch (RuntimeException ignored) {
            // Report honest foreground service status so UI never promises safe screen lock (#127).
            TripSessionHost.shared().setForegroundState(TripSessionHost.ForegroundState.UNAVAILABLE);
        }
        enterBusyUi(Mode.TRIP_RECORD, "Connecting Bluetooth adapter for continuous trip recording…");
    }

    private void handleTripCompletion(TripSessionHost.Completion c) {
        TripRecorderService.stopRecordingService(this);
        exitBusyUi();
        clearDiagnosticResults();
        activeTripSummary = c.summary;
        activeTripUnsaved = c.saveFailed;
        if (c.saveFailed && c.summary != null) {
            RetainedDiagnostics.shared().setUnsavedTripRecovery(c.summary);
        }
        reportStatus = c.message;
        if (c.summary != null) {
            summaryText = formatTripPlainText(c.summary);
        } else {
            String fallback = TripSessionHost.shared().latestSummaryText();
            summaryText = fallback == null ? "" : fallback;
        }
        renderReportView();
        setStatusText(c.message);
        if (c.saveFailed) {
            Toast.makeText(this,
                    "Trip finished, but saving to Trip Vault failed. Export now or tap Retry save.",
                    Toast.LENGTH_LONG).show();
        }
    }

    private void retrySaveTripToVault(TripRecorder.TripSummary trip) {
        if (trip == null || isSessionActive()) return;
        final File dir = tripsDir();
        setStatusText("Saving trip to Trip Vault…");
        new Thread(() -> {
            File saved = TripRecorder.saveToDirectory(dir, trip);
            ui.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                boolean isRecovery = (trip == RetainedDiagnostics.shared().unsavedTripRecovery());
                boolean isDisplayed = (activeTripSummary == trip);
                if (!isRecovery && !isDisplayed) return;
                if (saved != null) {
                    if (isRecovery) {
                        RetainedDiagnostics.shared().clearUnsavedTripRecovery();
                    }
                    if (isDisplayed) {
                        activeTripSummary = trip.withSavedFileName(saved.getName());
                        activeTripUnsaved = false;
                        reportStatus = "Trip saved to Trip Vault: " + saved.getName();
                        summaryText = formatTripPlainText(activeTripSummary);
                    }
                    setStatusText("Trip saved to Trip Vault (" + saved.getName() + ").");
                    renderReportView();
                } else {
                    if (isDisplayed) activeTripUnsaved = true;
                    setStatusText("Trip Vault save failed again. Export the trip report to keep your data.");
                    Toast.makeText(this,
                            "Still unable to write to Trip Vault. Use Export Trip Report to save.",
                            Toast.LENGTH_LONG).show();
                }
            });
        }, "trip-vault-retry-save").start();
    }

    private void openSavedTrips() {
        if (isSessionActive() || !canPresentDialog()) return;
        final int scanToken = ++libraryScanToken;
        final File dir = tripsDir();
        setStatusText("Loading saved trips…");
        new Thread(() -> {
            List<TripRecorder.SavedTripEntry> entries = TripRecorder.listSaved(dir);
            ui.post(() -> {
                if (scanToken != libraryScanToken || !canPresentDialog() || isSessionActive()) return;
                if (entries.isEmpty()) {
                    setStatusText("No saved trips yet.");
                    dialog()
                            .setTitle("Saved trips (Trip Vault)")
                            .setMessage("No trips recorded yet.\n\nStart Continuous Trip Recorder from the Diagnostics section to log OBD-II + GPS trips automatically. Completed trips are saved here for offline viewing, route heatmaps, and export (Interactive HTML, PDF, Markdown, CSV, GPX).")
                            .setPositiveButton("Close", null)
                            .show();
                    return;
                }
                setStatusText("Loaded " + entries.size() + (entries.size() == 1 ? " saved trip." : " saved trips."));
                String[] labels = new String[entries.size()];
                for (int i = 0; i < entries.size(); i++) {
                    TripRecorder.SavedTripEntry e = entries.get(i);
                    String nick = vehicleNickname(e.profileKey);
                    String vehicle = nick.isEmpty() ? e.profileKey : (nick + " (" + e.profileKey + ")");
                    labels[i] = e.startedIso + " · " + vehicle
                            + (e.truncated ? " [PARTIAL / TRUNCATED]" : "")
                            + (e.tags.isEmpty() ? "" : ("  [" + e.tags + "]")) + "\n"
                            + e.headline + " · " + e.totalSamples + " samples"
                            + (e.gpsFixCount > 0 ? (" · " + e.gpsFixCount + " GPS") : " · OBD only")
                            + (e.alertCount > 0 ? (" · " + e.alertCount + " alerts") : "");
                }
                dialog()
                        .setTitle("Saved trips (" + entries.size() + ")")
                        .setItems(labels, (d, which) -> showSavedTripActions(entries.get(which), scanToken))
                        .setNeutralButton("Trends & DPF", (d, w) -> openTripTrends())
                        .setNegativeButton("Close", null)
                        .show();
            });
        }, "trip-vault-list").start();
    }

    private void showSavedTripActions(TripRecorder.SavedTripEntry entry, int scanToken) {
        if (scanToken != libraryScanToken || !canPresentDialog() || isSessionActive()) return;
        String[] opts = new String[]{
                "Open Trip Report (Map, Heatmap & Analytics)",
                "Download All Report Files (.zip)",
                "Export Single Format (HTML / PDF / MD / CSV / GPX)…",
                "Edit notes / tags…",
                "Delete saved trip"
        };
        dialog()
                .setTitle(entry.startedIso + (entry.truncated ? " [PARTIAL]" : ""))
                .setItems(opts, (d, which) -> {
                    if (scanToken != libraryScanToken || isSessionActive()) return;
                    if (which == 0 || which == 1 || which == 2) {
                        final boolean bundleAfter = (which == 1);
                        final boolean exportAfter = (which == 2);
                        setStatusText("Loading trip " + entry.fileName + "…");
                        new Thread(() -> {
                            TripRecorder.TripSummary loaded = TripRecorder.loadFromFile(entry.file);
                            ui.post(() -> {
                                if (scanToken != libraryScanToken || isFinishing() || isDestroyed() || isSessionActive()) return;
                                if (loaded == null) {
                                    setStatusText("Could not load trip file (corrupted or truncated).");
                                    Toast.makeText(this, "Could not load saved trip file.", Toast.LENGTH_LONG).show();
                                    return;
                                }
                                clearDiagnosticResults();
                                loadCaptureIntoEditor(null, false, true);
                                activeTripSummary = loaded;
                                activeTripUnsaved = false;
                                activeTripMetric = "Vehicle speed";
                                started = loaded.startedIso;
                                reportStatus = loaded.truncated
                                        ? "Loaded PARTIAL/TRUNCATED trip from Trip Vault (file incomplete)."
                                        : "Loaded saved trip from Trip Vault.";
                                summaryText = formatTripPlainText(loaded);
                                activeTab = TAB_SUMMARY;
                                setStatusText((loaded.truncated ? "Loaded partial trip · " : "Loaded trip · ") + loaded.headline());
                                renderReportView();
                                if (bundleAfter) exportTripBundleZip(loaded);
                                else if (exportAfter) showTripExportPicker(loaded);
                            });
                        }, "trip-vault-load").start();
                    } else if (which == 3) {
                        new Thread(() -> {
                            TripRecorder.TripSummary loaded = TripRecorder.loadFromFile(entry.file);
                            ui.post(() -> {
                                if (scanToken != libraryScanToken || !canPresentDialog() || isSessionActive()) return;
                                if (loaded == null || loaded.truncated) {
                                    Toast.makeText(this, "Cannot edit notes on a truncated/corrupt trip file.", Toast.LENGTH_LONG).show();
                                    return;
                                }
                                openEditTripNotes(loaded);
                            });
                        }, "trip-notes-load").start();
                    } else if (which == 4) {
                        dialog()
                                .setTitle("Delete saved trip?")
                                .setMessage("Permanently remove " + entry.fileName + " (" + entry.headline + ") from the Trip Vault?")
                                .setNegativeButton("Cancel", null)
                                .setPositiveButton("Delete", (d2, w2) -> {
                                    boolean deleted = TripRecorder.deleteTrip(entry.file);
                                    if (deleted && activeTripSummary != null
                                            && entry.fileName.equals(activeTripSummary.savedFileName)) {
                                        activeTripSummary = null;
                                        activeTripUnsaved = false;
                                        summaryText = "";
                                        renderReportView();
                                    }
                                    setStatusText(deleted ? "Deleted trip " + entry.fileName : "Could not delete trip.");
                                })
                                .show();
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void chooseEnhancedEngineMode() {
        if (!canPresentDialog() || isSessionActive()) return;
        String[] items = {
                "Curated 4N13 Diesel Snapshot (DPF · Boost · Injectors · Switches)",
                "4N13 Live Byte/Bit Watch (highlights live changes as you press pedals/switches)",
                "Full Read-Only Discovery Sweep (21 00–21 FF · ~20–30 s)"
        };
        dialog()
                .setTitle("4N13 Enhanced Mode 21 (Read-Only)")
                .setItems(items, (d, which) -> {
                    Mode m = which == 0 ? Mode.DIESEL_ENHANCED
                            : (which == 1 ? Mode.DIESEL_ENHANCED_LIVE : Mode.DIESEL_ENHANCED_SWEEP);
                    startSession(m, null);
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void chooseEtacsLiveMode() {
        if (!canPresentDialog() || isSessionActive()) return;
        String[] items = {
                "ETACS Live Switch & Input Monitor (620 → 504 · live bit toggles)",
                "ETACS & Body Modules Snapshot (ETACS · Meter · A/C · TPMS · ABS)"
        };
        dialog()
                .setTitle("ETACS & Body Live Data (Read-Only)")
                .setItems(items, (d, which) -> startSession(
                        which == 0 ? Mode.ETACS_LIVE_DATA : Mode.BODY_STATUS_SCAN, null))
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void exportEnhancedTextReport(String text, String fileName) {
        if (text == null || text.isEmpty()) return;
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        RetainedDiagnostics.writePendingText(getCacheDir(), bytes, REQ_SAVE_ENHANCED_TXT);
        pendingBytes = bytes;
        pendingExportReq = REQ_SAVE_ENHANCED_TXT;
        pendingExportFileName = fileName == null || fileName.isEmpty() ? "Diamond_Mode21.txt" : fileName;
        createDocument(REQ_SAVE_ENHANCED_TXT, "text/plain", pendingExportFileName);
    }

    private void openTripTrends() {
        if (!canPresentDialog() || isSessionActive()) return;
        final int scanToken = ++libraryScanToken;
        TripVaultUi.UiGuard guard = () -> scanToken == libraryScanToken && canPresentDialog() && !isSessionActive();
        TripVaultUi.showTrendsDialog(this, theme, tripsDir(), guard, (markdown, fileName) -> {
            if (!guard.isAlive()) return;
            byte[] bytes = markdown.getBytes(StandardCharsets.UTF_8);
            RetainedDiagnostics.writePendingTrendsMarkdown(getCacheDir(), bytes, REQ_SAVE_TRENDS_MD);
            pendingBytes = bytes;
            pendingExportReq = REQ_SAVE_TRENDS_MD;
            pendingExportFileName = fileName;
            createDocument(REQ_SAVE_TRENDS_MD, "text/markdown", fileName);
        }, this::trackDialog);
    }

    private void chooseVaultBackupAction() {
        if (!canPresentDialog() || isSessionActive()) return;
        String[] items = {
                "Export all saved trips to backup archive (.zip)",
                "Import trips from backup archive (.zip)"
        };
        dialog()
                .setTitle("Trip Vault Backup & Restore")
                .setItems(items, (d, which) -> {
                    if (which == 0) {
                        exportTripVaultZip();
                    } else {
                        openDocument(REQ_IMPORT_VAULT_ZIP);
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void exportTripVaultZip() {
        if (!canPresentDialog() || isSessionActive()) return;
        final int opToken = ++libraryScanToken;
        setStatusText("Packaging Trip Vault backup (.zip)…");
        File dir = tripsDir();
        final File zipCache = RetainedDiagnostics.createPendingZipFile(getCacheDir());
        new Thread(() -> {
            try {
                TripVaultArchive.ExportResult res = TripVaultArchive.exportZipToFile(dir, zipCache);
                ui.post(() -> {
                    if (opToken != libraryScanToken || !canPresentDialog() || isSessionActive()) {
                        RetainedDiagnostics.deleteFileQuietly(zipCache);
                        return;
                    }
                    if (res.exportedCount == 0) {
                        RetainedDiagnostics.deleteFileQuietly(zipCache);
                        setStatusText("No saved trips to back up.");
                        Toast.makeText(this, res.summary, Toast.LENGTH_LONG).show();
                        return;
                    }
                    String fileName = TripVaultArchive.suggestedZipName(VehicleCheck.timestamp());
                    Runnable launchPicker = () -> {
                        if (opToken != libraryScanToken || !canPresentDialog() || isSessionActive()) {
                            RetainedDiagnostics.deleteFileQuietly(zipCache);
                            return;
                        }
                        if (pendingVaultZipFile != null && !pendingVaultZipFile.equals(zipCache)) {
                            RetainedDiagnostics.deleteFileQuietly(pendingVaultZipFile);
                        }
                        pendingVaultZipFile = zipCache;
                        pendingBytes = null;
                        pendingExportReq = REQ_SAVE_VAULT_ZIP;
                        pendingExportFileName = fileName;
                        setStatusText("Choose where to save " + fileName + "…");
                        createDocument(REQ_SAVE_VAULT_ZIP, "application/zip", fileName);
                    };
                    if (res.incomplete) {
                        dialog()
                                .setTitle("Partial backup created")
                                .setMessage(res.summary + "\n\nSave this partial archive anyway?")
                                .setNegativeButton("Cancel", (d, w) -> {
                                    RetainedDiagnostics.deleteFileQuietly(zipCache);
                                    setStatusText("Trip Vault backup cancelled.");
                                })
                                .setPositiveButton("Save archive (.zip)", (d, w) -> launchPicker.run())
                                .setOnCancelListener(d -> RetainedDiagnostics.deleteFileQuietly(zipCache))
                                .show();
                    } else {
                        launchPicker.run();
                    }
                });
            } catch (IOException | RuntimeException e) {
                RetainedDiagnostics.deleteFileQuietly(zipCache);
                ui.post(() -> {
                    if (opToken != libraryScanToken || isFinishing() || isDestroyed()) return;
                    setStatusText("Failed to package Trip Vault backup.");
                    Toast.makeText(this, "Backup packaging failed: " + e.getMessage(), Toast.LENGTH_LONG).show();
                });
            }
        }, "trip-vault-zip").start();
    }

    private void openEditTripNotes(TripRecorder.TripSummary trip) {
        if (trip == null || trip.savedFileName.isEmpty() || !canPresentDialog() || isSessionActive()) return;
        File tripFile = new File(tripsDir(), trip.savedFileName);
        TripVaultUi.showNotesTagsDialog(this, theme, trip, (newNotes, newTags) -> {
            new Thread(() -> {
                boolean ok = TripRecorder.updateTripMetadata(tripFile, newNotes, newTags);
                ui.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    if (!ok) {
                        Toast.makeText(this, "Could not save trip notes/tags.", Toast.LENGTH_LONG).show();
                        return;
                    }
                    if (activeTripSummary != null && trip.savedFileName.equals(activeTripSummary.savedFileName)) {
                        activeTripSummary = activeTripSummary.withNotesAndTags(newNotes, newTags);
                        summaryText = formatTripPlainText(activeTripSummary);
                        renderReportView();
                    }
                    setStatusText("Updated notes & tags for " + trip.savedFileName + ".");
                    Toast.makeText(this, "Trip notes & tags saved.", Toast.LENGTH_SHORT).show();
                });
            }, "trip-notes-save").start();
        }, this::trackDialog);
    }

    private static String formatTripPlainText(TripRecorder.TripSummary t) {
        StringBuilder sb = new StringBuilder();
        sb.append("Continuous Trip Report · Diamond Controller ").append(t.appVersion).append('\n');
        sb.append("Vehicle · ").append(t.vehicleHeaderLabel()).append('\n');
        if (t.truncated) {
            sb.append("Integrity · PARTIAL / TRUNCATED file (reloaded with incomplete samples)\n");
        }
        sb.append("Started · ").append(t.startedIso).append('\n');
        sb.append("Ended · ").append(t.endedIso).append('\n');
        sb.append("Stopped · ").append(t.stopReason).append('\n');
        sb.append("Duration · ").append(TripRecorder.formatDuration(t.durationMs))
          .append(" (").append(TripRecorder.formatDuration(t.movingTimeMs)).append(" moving · ")
          .append(TripRecorder.formatDuration(t.idleTimeMs)).append(" idle)\n");
        sb.append(String.format(Locale.ROOT, "Distance · %.2f km (%s · GPS %.2f km · OBD %.2f km)\n",
                t.distanceKm, t.distanceSource, t.gpsDistanceKm, t.obdDistanceKm));
        sb.append(String.format(Locale.ROOT, "Speed · Avg %.1f · Moving %.1f · Max %.0f km/h\n",
                t.avgSpeedKmh, t.avgMovingSpeedKmh, t.maxSpeedKmh));
        if (t.hasSpeedoOffset) {
            sb.append(String.format(Locale.ROOT, "Speedo vs GPS · %+.1f%%\n", t.speedoOffsetPct));
        }
        if (t.hasAltitude) {
            sb.append(String.format(Locale.ROOT, "Elevation · +%.0f m / -%.0f m (%.0f to %.0f m)\n",
                    t.elevationGainM, t.elevationLossM, t.minAltitudeM, t.maxAltitudeM));
        }
        if (t.estimatedFuelLiters > 0.01) {
            sb.append(String.format(Locale.ROOT, "Fuel · %.2f L", t.estimatedFuelLiters));
            if (t.avgFuelL100Km > 0.1) sb.append(String.format(Locale.ROOT, " (%.1f L/100 km)", t.avgFuelL100Km));
            if (!t.fuelSource.isEmpty()) sb.append(" · ").append(t.fuelSource);
            sb.append('\n');
        }
        String boostRangeNote = t.boostMeasurementNote();
        if (!boostRangeNote.isEmpty()) {
            sb.append("Boost range · ").append(boostRangeNote).append('\n');
        }
        sb.append(String.format(Locale.ROOT, "Capture · %d samples (%.2f Hz) · %d GPS fixes · %d alerts",
                t.totalSamples, t.sampleRateHz, t.gpsFixCount, t.totalObservedAlerts));
        if (t.totalObservedAlerts > t.alertEvents.size()) {
            sb.append(" (").append(t.alertEvents.size()).append(" retained)");
        }
        sb.append('\n');
        if (!t.channels.isEmpty()) {
            sb.append("\nRecorded Channels (Min / Avg / Max)\n");
            for (TripRecorder.ChannelStats cs : t.channels.values()) {
                if (cs.count == 0) continue;
                sb.append("  ").append(cs.name).append(" · ")
                  .append(cs.formatVal(cs.min)).append(" / ")
                  .append(cs.formatVal(cs.avg())).append(" / ")
                  .append(cs.formatVal(cs.max)).append('\n');
            }
        }
        return sb.toString().trim();
    }

    private void enterBusyUi(Mode mode, String statusText) {
        activeTab = TAB_SUMMARY;
        renderReportView();
        scroll.setKeepScreenOn(mode != Mode.TRIP_RECORD);
        vehicleActions(false);
        adapterCaption.setVisibility(View.GONE);
        settings.setVisibility(View.GONE);
        picker.setVisibility(View.GONE);
        boolean isCriticalWrite = mode == Mode.WRITE_CUSTOM || mode == Mode.WRITE_VARIANT;
        action.setEnabled(true);
        action.setText(mode == Mode.TRIP_RECORD ? "Stop & save trip"
                : (isLiveMode(mode) ? "Stop live"
                : (mode == Mode.DIESEL_ENHANCED_LIVE || mode == Mode.ETACS_LIVE_DATA ? "Stop live watch"
                : (mode == Mode.BATTERY_TEST ? "Stop test"
                : (mode == Mode.READINESS_ASSIST ? "Stop assistant"
                : (isCriticalWrite ? "Force cancel write" : "Cancel"))))));
        action.setBackground(theme.ripplePanel(isCriticalWrite ? theme.rust : theme.accent, dp(12)));
        scroll.scrollTo(0, 0);
        setStatusText(statusText);
    }

    private void exitBusyUi() {
        scroll.setKeepScreenOn(false);
        action.setText("Check adapter");
        action.setBackground(theme.ripplePanel(theme.accent, dp(12)));
        adapterCaption.setVisibility(View.VISIBLE);
        settings.setVisibility(View.VISIBLE);
        if (btReady && !devices.isEmpty()) {
            picker.setVisibility(View.VISIBLE);
            vehicleActions(true);
        } else {
            refresh();
        }
    }

    /** Starts a new session only if idle; never cancels an active session from a tile or confirmation dialog (#48). */
    private void startSession(Mode mode, VehicleCheck.WriteRequest writeReq) {
        startSession(mode, writeReq, null);
    }

    private void startSession(Mode mode, VehicleCheck.WriteRequest writeReq, VehicleCheck.ClearRequest clearReq) {
        if (isSessionActive()) {
            setStatusText("Wait for the active session to finish first.");
            return;
        }
        startOrCancel(mode, writeReq, clearReq);
    }

    private void startOrCancel(Mode mode, VehicleCheck.WriteRequest writeReq) {
        startOrCancel(mode, writeReq, null);
    }

    private void startOrCancel(Mode mode, VehicleCheck.WriteRequest writeReq, VehicleCheck.ClearRequest clearReq) {
        if (TripSessionHost.shared().isRunning()) {
            TripSessionHost.shared().requestStop();
            setStatusText("Stopping & saving trip…");
            return;
        }
        if (WriteSessionHost.shared().isRunning()) {
            Mode runningMode = WriteSessionHost.shared().activeMode();
            if (runningMode == Mode.WRITE_CUSTOM || runningMode == Mode.WRITE_VARIANT) {
                dialog()
                        .setTitle("ETACS write in progress")
                        .setMessage("Interrupting an active ETACS write can cut off CAN frames mid-transfer or leave DTC storage paused until the next ignition cycle.\n\nOnly force-cancel if the adapter is unresponsive.")
                        .setNegativeButton("Keep waiting", null)
                        .setPositiveButton("Force cancel", (d, w) ->
                                WriteSessionHost.shared().forceCancel("Write force-cancelled by user. Re-read ETACS to verify state."))
                        .show();
                return;
            }
            WriteSessionHost.shared().forceCancel("ECU operation cancelled by user.");
            return;
        }
        if (session != null) {
            final Session running = session;
            String stopMsg = isLiveMode(running.mode) ? "Live stopped."
                    : (running.mode == Mode.DIESEL_ENHANCED_LIVE ? "4N13 live watch stopped."
                    : (running.mode == Mode.ETACS_LIVE_DATA ? "ETACS live monitor stopped."
                    : (running.mode == Mode.BATTERY_TEST ? "Battery test stopped."
                    : (running.mode == Mode.READINESS_ASSIST ? "Readiness assistant stopped." : "Check cancelled."))));
            running.requestGracefulStop(stopMsg, 2500L, true);
            return;
        }
        if (permissionNeeded) { requestPermissions(new String[]{PERMISSION}, 1); return; }
        int index = picker.getSelectedItemPosition() - 1;
        if (index < 0 || index >= devices.size()) { setStatusText("Choose your OBD adapter first."); return; }

        started = VehicleCheck.timestamp();
        reportStatus = "";
        summaryText = "";
        libraryScanToken++;
        BluetoothDevice device = devices.get(index);
        long timeoutMs = mode == Mode.ADAPTER ? 20000L
                : (mode == Mode.DIESEL_ENHANCED_SWEEP || mode == Mode.BODY_STATUS_SCAN ? 240000L
                : (mode == Mode.INSPECTION_REPORT ? 180000L
                : (mode == Mode.HEALTH_SCAN || mode == Mode.WRITE_VARIANT ? 120000L
                : (mode == Mode.ETACS_LIVE_DATA || mode == Mode.DIESEL_ENHANCED_LIVE ? 75000L
                : (mode == Mode.ETACS_FULL || mode == Mode.WRITE_CUSTOM || mode == Mode.DIESEL_ENHANCED ? 60000L
                : (mode == Mode.BATTERY_TEST ? 45000L : 35000L))))));

        if (VehicleCheck.isWriteMode(mode)) {
            final Context appCtx = getApplicationContext();
            boolean launched = WriteSessionHost.shared().start(
                    mode,
                    started,
                    new BluetoothWriteTransport(device),
                    writeReq,
                    clearReq,
                    null,
                    (vin, part, bank, liveData) -> savePreWriteAutoBackup(appCtx, vin, part, bank, liveData),
                    timeoutMs,
                    writeListener,
                    device.getAddress());
            if (!launched) {
                setStatusText("Another ECU write or clear operation is already running.");
                return;
            }
            // Clear stale diagnostic cards so the write/clear report is visible (#36) while keeping editor state.
            clearDiagnosticResults();
            String busyMsg = mode == Mode.CLEAR_ETACS_DTCS
                    ? "Connecting to clear ETACS DTCs…"
                    : (mode == Mode.CLEAR_MODULE_DTCS && clearReq != null
                    ? "Connecting to clear " + clearReq.moduleName + " DTCs…"
                    : "Connecting for ETACS write…");
            enterBusyUi(mode, busyMsg);
            return;
        }

        loadCaptureIntoEditor(null, false, true);
        clearDiagnosticResults();
        if (isLiveMode(mode)) {
            activeLiveLog = new LiveSessionLog();
            activeLiveLog.setCustomPreset(mode == Mode.LIVE_CUSTOM);
            activeLiveLog.setDieselPreset(mode == Mode.LIVE_DIESEL);
        }
        filterBox.setText("");
        modifiedOnlyBox.setChecked(false);
        session = new Session(device, mode, mode == Mode.LIVE_CUSTOM ? selectedCustomPids : Collections.emptyList());
        enterBusyUi(mode, "Connecting over serial Bluetooth…");
        ui.postDelayed(session.timeout, timeoutMs);
        new Thread(session, "adapter-check").start();
    }

    private void handleWriteCompletion(WriteSessionHost.Completion c) {
        exitBusyUi();
        started = c.started;
        summaryText = c.summaryText;
        reportStatus = c.message;
        // Clear any lingering diagnostic cards (e.g. from before a background write) so the write/clear result shows (#36).
        clearDiagnosticResults();

        EditorState.ApplyResult applied = editor.applySessionResult(
                c.mode, c.capture, c.outcome, c.transportConnected, c.preflightRefused, c.adapterAddress);

        renderReportView();
        String finalStatus = applied.invalidatedBaseline
                ? c.message + " Tap Read ETACS Variant + Custom before making further edits."
                : c.message;
        setStatusText(finalStatus);

        if (applied.preservedOtherBankEdits) {
            Toast.makeText(this, "Staged edits in the other coding bank were preserved.", Toast.LENGTH_LONG).show();
        } else if (applied.droppedUnrelatedVariant) {
            Toast.makeText(this, "Previous unrelated Variant data was cleared.", Toast.LENGTH_LONG).show();
        }

        if (!canPresentDialog()) return;
        Etacs.WriteOutcome outcome = c.outcome;
        boolean confirmedReboot = outcome != null && outcome.ok && outcome.rebooted && outcome.verified;

        if (applied.hasUnappliedCustomEdits()) {
            String diff = EtacsCatalog.formatDiff(
                    EtacsCatalog.Bank.CUSTOM, applied.unappliedCustomBaseline, applied.unappliedCustomStaged);
            String capPart = editor.activeCapture != null ? editor.activeCapture.part : "";
            String capVin = editor.activeCapture != null ? editor.activeCapture.vin : "";
            AlertDialog.Builder dlg = dialog()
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
            dialog()
                    .setTitle("Variant written & ETACS rebooted")
                    .setMessage("Variant coding was written, verified, and ETACS rebooted. Mitsubishi ETACS typically resets Custom coding after a Variant write.\n\nWould you like to restore your saved Custom (.cuf) backup now?")
                    .setNegativeButton("Later", null)
                    .setPositiveButton("Restore Custom (.cuf)", (d, w) -> openDocument(REQ_RESTORE_FILE))
                    .show();
        } else if (outcome != null && !outcome.ok && (outcome.uncertain || outcome.wrote)) {
            dialog()
                    .setTitle("ETACS write requires attention")
                    .setMessage(finalStatus)
                    .setPositiveButton("OK", null)
                    .show();
        }
    }

    private String interruption() {
        return session != null && isLiveMode(session.mode)
                ? "Live stopped when the screen closed. Last complete reading shown. Start live to reconnect."
                : (session != null && (session.mode == Mode.DIESEL_ENHANCED_LIVE || session.mode == Mode.ETACS_LIVE_DATA)
                ? "Live watch stopped when the screen closed. Captured Mode 21 blocks shown."
                : (session != null && session.mode == Mode.BATTERY_TEST
                ? "Battery test stopped when the screen closed. Readings captured so far are shown."
                : (session != null && session.mode == Mode.READINESS_ASSIST
                ? "Readiness assistant stopped when the screen closed. Latest monitor state shown."
                : "Check interrupted. Please retry.")));
    }

    @Override protected void onStop() {
        resumed = false;
        libraryScanToken++;
        // Lifecycle backgrounding must be idempotent if graceful stop is already underway (#177).
        if (session != null) session.requestGracefulStop(interruption(), 1500L, false);
        // Detach UI from any active write or background trip WITHOUT cancelling or closing the Bluetooth socket (#24).
        WriteSessionHost.shared().detach(writeListener);
        TripSessionHost.shared().detach(tripListener);
        super.onStop();
    }

    @Override protected void onDestroy() {
        dismissActiveDialog();
        libraryScanToken++;
        if (session != null) session.detachForDestroy();
        if (isFinishing()) {
            RetainedDiagnostics.shared().clear();
            RetainedDiagnostics.shared().cancelAllPendingTripExports();
            RetainedDiagnostics.clearPendingCsv(getCacheDir());
            RetainedDiagnostics.clearPendingUnappliedCuf(getCacheDir());
            RetainedDiagnostics.clearPendingHtml(getCacheDir());
            RetainedDiagnostics.clearPendingPdf(getCacheDir());
            RetainedDiagnostics.clearPendingMarkdown(getCacheDir());
            RetainedDiagnostics.clearPendingTrendsMarkdown(getCacheDir());
            RetainedDiagnostics.clearPendingGpx(getCacheDir());
            RetainedDiagnostics.clearPendingText(getCacheDir());
            RetainedDiagnostics.deleteFileQuietly(pendingVaultZipFile);
            pendingVaultZipFile = null;
            RetainedDiagnostics.deleteFileQuietly(pendingTripBundleZipFile);
            pendingTripBundleZipFile = null;
            RetainedDiagnostics.cleanupStalePendingZips(getCacheDir(), null, null);
        }
        super.onDestroy();
    }

    private static final class BluetoothWriteTransport implements WriteSessionHost.Transport {
        private final BluetoothDevice device;
        private BluetoothSocket socket;
        private boolean closed;

        BluetoothWriteTransport(BluetoothDevice device) {
            this.device = device;
        }

        @Override public void connect() throws IOException {
            synchronized (this) {
                if (closed) throw new IOException("Transport closed");
            }
            BluetoothSocket s = device.createRfcommSocketToServiceRecord(SPP);
            synchronized (this) {
                if (closed) {
                    try { s.close(); } catch (IOException ignored) {}
                    throw new IOException("Transport closed");
                }
                socket = s;
            }
            s.connect();
        }

        @Override public synchronized InputStream input() throws IOException {
            if (closed || socket == null) throw new IOException("Socket closed");
            return socket.getInputStream();
        }

        @Override public synchronized OutputStream output() throws IOException {
            if (closed || socket == null) throw new IOException("Socket closed");
            return socket.getOutputStream();
        }

        @Override public void settle(InputStream in) throws IOException, InterruptedException {
            Probe.settle(in);
        }

        @Override public void close() {
            BluetoothSocket s;
            synchronized (this) {
                closed = true;
                s = socket;
                socket = null;
            }
            if (s != null) {
                try { s.close(); } catch (IOException ignored) {}
            }
        }
    }

    private final class Session implements Runnable {
        private static final long EXCHANGE_WATCHDOG_MS = 25_000L;
        final BluetoothDevice device;
        final Mode mode;
        final List<Parameter> customPids;
        volatile BluetoothSocket socket;
        volatile boolean cancelled;
        volatile boolean stopping;
        volatile boolean linked;
        volatile boolean timedOut;
        volatile String pendingStopMsg;
        volatile Thread workerThread;
        volatile String adapterInfo = "";
        final Runnable timeout = () -> {
            timedOut = true;
            stop(Probe.Outcome.TIMEOUT.title + ". " + Probe.Outcome.TIMEOUT.advice,
                    null, null, null, null, null, null, null, null, null, null, null, null);
        };
        final Runnable exchangeWatchdog = () -> {
            timedOut = true;
            stop(Probe.Outcome.TIMEOUT.title + ". " + Probe.Outcome.TIMEOUT.advice,
                    null, null, null, null, null, null, null, null, null, null, null, null);
        };
        final Runnable forceCloseFallback = () -> stop(
                (pendingStopMsg != null ? pendingStopMsg : "Check stopped.")
                        + " Warning: adapter/ECU session cleanup timed out before closing.",
                null, null, null, null, null, null, null, null, null, null, null, null);

        Session(BluetoothDevice device, Mode mode, List<Parameter> customPids) {
            this.device = device;
            this.mode = mode;
            this.customPids = customPids == null ? Collections.emptyList() : new ArrayList<>(customPids);
        }

        void close() {
            BluetoothSocket s = socket;
            if (s != null) try { s.close(); } catch (IOException ignored) {}
        }

        /**
         * Requests a cooperative graceful stop so VehicleCheck / EnhancedEngineScan / EtacsLiveData
         * can close open diagnostic sessions (10 01 / 10 81) and reset ELM327 (ATD) before the
         * Bluetooth socket closes (#152, #177). Lifecycle repeats (allowForceClose=false) are idempotent;
         * explicit Force close (allowForceClose=true) closes immediately with a visible cleanup warning.
         */
        void requestGracefulStop(String stopMsg, long graceMs, boolean allowForceClose) {
            if (session != this) return;
            if (!linked) {
                stop(stopMsg, null, null, null, null, null, null, null, null, null, null, null, null);
                return;
            }
            if (stopping) {
                if (!allowForceClose) {
                    // Already performing cooperative cleanup; keep grace timer running instead of cutting socket (#177).
                    return;
                }
                String warnMsg = (stopMsg != null ? stopMsg : "Check force-closed.")
                        + " Warning: force-closed before adapter/ECU cleanup finished.";
                stop(warnMsg, null, null, null, null, null, null, null, null, null, null, null, null);
                return;
            }
            stopping = true;
            cancelled = true;
            pendingStopMsg = stopMsg;
            Thread t = workerThread;
            if (t != null) t.interrupt();
            setStatusText("Stopping & closing ECU session…");
            action.setText("Force close");
            ui.removeCallbacks(forceCloseFallback);
            ui.postDelayed(forceCloseFallback, graceMs);
        }

        void detachForDestroy() {
            if (session != this) return;
            session = null;
            cancelled = true;
            stopping = true;
            ui.removeCallbacks(timeout);
            ui.removeCallbacks(exchangeWatchdog);
            ui.removeCallbacks(forceCloseFallback);
            Thread t = workerThread;
            if (t != null) t.interrupt();
            final BluetoothSocket sock = socket;
            if (sock != null) {
                new Thread(() -> {
                    try { Thread.sleep(1200L); } catch (InterruptedException ignored) {}
                    try { sock.close(); } catch (IOException ignored) {}
                }, "bt-grace-close").start();
            }
        }

        void stop(String message, Etacs.Capture cap, Etacs.WriteOutcome outcome,
                  MultiEcuScan.Report health, ObdReadiness.Report readiness,
                  VehicleCheck.TelemetryFrame telemetry, ObdVehicleInfo.Report vehicleInfo,
                  BatteryTest.Report battery, AdapterProfiler.Report adapterProfile,
                  InspectionReport.Report inspection, ReadinessAssistant.Report readinessAssist,
                  EnhancedEngineScan.Report enhancedEngine, EtacsLiveData.Report etacsLive) {
            if (session != this) return;
            session = null;
            cancelled = true;
            stopping = true;
            ui.removeCallbacks(timeout);
            ui.removeCallbacks(exchangeWatchdog);
            ui.removeCallbacks(forceCloseFallback);
            new Thread(this::close).start();
            exitBusyUi();
            reportStatus = message;
            if (adapterInfo != null && !adapterInfo.isEmpty()) {
                lastScanAdapterInfo = adapterInfo;
            }
            activeTripSummary = null;
            activeTripLive = null;

            if (enhancedEngine != null || (mode == Mode.DIESEL_ENHANCED_LIVE && activeEnhancedEngine != null)) {
                EnhancedEngineScan.Report base = enhancedEngine != null ? enhancedEngine : activeEnhancedEngine;
                activeEnhancedEngine = base.liveActive ? base.stopped(message) : base;
                summaryText = activeEnhancedEngine.text;
                activeEtacsLive = null;
                activeInspection = null;
                activeAdapterProfile = null;
                activeHealthReport = null;
                activeReadiness = null;
                activeVehicleInfo = null;
                activeBatteryReport = null;
                activeTelemetry = null;
                activeReadinessAssist = null;
            } else if (etacsLive != null || (mode == Mode.ETACS_LIVE_DATA && activeEtacsLive != null)) {
                EtacsLiveData.Report base = etacsLive != null ? etacsLive : activeEtacsLive;
                activeEtacsLive = base.liveActive ? base.stopped(message) : base;
                summaryText = activeEtacsLive.text;
                activeEnhancedEngine = null;
                activeInspection = null;
                activeAdapterProfile = null;
                activeHealthReport = null;
                activeReadiness = null;
                activeVehicleInfo = null;
                activeBatteryReport = null;
                activeTelemetry = null;
                activeReadinessAssist = null;
            } else if (inspection != null) {
                activeInspection = inspection;
                activeEnhancedEngine = null;
                activeEtacsLive = null;
                activeHealthReport = null;
                activeReadiness = null;
                activeVehicleInfo = null;
                activeBatteryReport = null;
                activeTelemetry = null;
                activeAdapterProfile = null;
                activeReadinessAssist = null;
                if (inspection.health != null && inspection.health.modules.size() > 1) {
                    DiagnosticHistory.Record rec = DiagnosticHistory.fromHealthReport(
                            inspection.health, inspection.maskedVin, inspection.vehicleId, System.currentTimeMillis());
                    if (rec != null) {
                        rememberProfileForAdapter(device.getAddress(), rec.profileKey);
                        saveDiagnosticHistoryAsync(rec);
                    }
                }
            } else if (adapterProfile != null) {
                activeAdapterProfile = adapterProfile;
                activeEnhancedEngine = null;
                activeEtacsLive = null;
                activeInspection = null;
                activeHealthReport = null;
                activeReadiness = null;
                activeVehicleInfo = null;
                activeBatteryReport = null;
                activeTelemetry = null;
                activeReadinessAssist = null;
            } else if (readinessAssist != null || (mode == Mode.READINESS_ASSIST && activeReadinessAssist != null)) {
                ReadinessAssistant.Report base = readinessAssist != null ? readinessAssist : activeReadinessAssist;
                String stopNote = (message != null && !message.startsWith("Readiness assistant stopped.")) ? message : "";
                activeReadinessAssist = base.stopped(stopNote);
                summaryText = activeReadinessAssist.text;
                activeEnhancedEngine = null;
                activeEtacsLive = null;
                activeInspection = null;
                activeAdapterProfile = null;
                activeHealthReport = null;
                activeReadiness = null;
                activeVehicleInfo = null;
                activeBatteryReport = null;
                activeTelemetry = null;
            } else {
                if (health != null) {
                    activeHealthReport = health;
                    activeEnhancedEngine = null;
                    activeEtacsLive = null;
                    activeReadiness = null;
                    activeVehicleInfo = null;
                    activeBatteryReport = null;
                    activeTelemetry = null;
                    activeAdapterProfile = null;
                    activeInspection = null;
                    activeReadinessAssist = null;
                    if (mode == Mode.HEALTH_SCAN && health.modules.size() > 1) {
                        DiagnosticHistory.Record rec = DiagnosticHistory.fromHealthReport(health, "", System.currentTimeMillis());
                        if (rec != null) {
                            rememberProfileForAdapter(device.getAddress(), rec.profileKey);
                            saveDiagnosticHistoryAsync(rec);
                        }
                    }
                }
                if (readiness != null) {
                    activeReadiness = readiness;
                    activeEnhancedEngine = null;
                    activeEtacsLive = null;
                    activeHealthReport = null;
                    activeVehicleInfo = null;
                    activeBatteryReport = null;
                    activeTelemetry = null;
                    activeAdapterProfile = null;
                    activeInspection = null;
                    activeReadinessAssist = null;
                    String profileKey = rememberedProfileForAdapter(device.getAddress());
                    if (profileKey.isEmpty()) profileKey = "OBD " + readiness.source;
                    saveDiagnosticHistoryAsync(DiagnosticHistory.fromReadinessReport(readiness, profileKey, System.currentTimeMillis()));
                }
                if (vehicleInfo != null) {
                    activeVehicleInfo = vehicleInfo;
                    activeEnhancedEngine = null;
                    activeEtacsLive = null;
                    activeHealthReport = null;
                    activeReadiness = null;
                    activeBatteryReport = null;
                    activeTelemetry = null;
                    activeAdapterProfile = null;
                    activeInspection = null;
                    activeReadinessAssist = null;
                    if (vehicleInfo.vinState == ObdVehicleInfo.FieldState.OK && !vehicleInfo.vin.isEmpty()
                            && rememberedProfileForAdapter(device.getAddress()).isEmpty()) {
                        rememberProfileForAdapter(device.getAddress(), BackupLibrary.maskVin(vehicleInfo.vin));
                    }
                }
                if (battery != null) {
                    activeBatteryReport = battery;
                    activeEnhancedEngine = null;
                    activeEtacsLive = null;
                    activeHealthReport = null;
                    activeReadiness = null;
                    activeVehicleInfo = null;
                    activeTelemetry = null;
                    activeAdapterProfile = null;
                    activeInspection = null;
                    activeReadinessAssist = null;
                } else if (mode == Mode.BATTERY_TEST && activeBatteryReport != null && activeBatteryReport.running) {
                    // Finalize live battery report on manual Stop / onStop / timeout (#41).
                    activeBatteryReport = activeBatteryReport.stopped();
                    summaryText = activeBatteryReport.text;
                }
                if (telemetry != null) {
                    activeTelemetry = telemetry;
                    activeEnhancedEngine = null;
                    activeEtacsLive = null;
                    activeHealthReport = null;
                    activeReadiness = null;
                    activeVehicleInfo = null;
                    activeBatteryReport = null;
                    activeAdapterProfile = null;
                    activeInspection = null;
                    activeReadinessAssist = null;
                }
            }
            if (isLiveMode(mode) && activeLiveLog != null && activeLiveLog.rowCount() > 0) {
                summaryText = (summaryText.isEmpty() ? "" : summaryText + "\n\n") + activeLiveLog.formatSessionSummary();
            }
            if (cap != null && cap.fromLive && !cap.part.isEmpty()) {
                rememberProfileForAdapter(device.getAddress(), "ETACS " + cap.part);
            }

            editor.applySessionResult(mode, cap, outcome, false, false, device.getAddress());
            renderReportView();
            setStatusText(message);
        }

        void onTelemetry(VehicleCheck.TelemetryFrame frame) {
            if (session != this || frame == null) return;
            activeTelemetry = frame;
            if (frame.live && activeLiveLog != null) {
                activeLiveLog.record(frame);
            }
            renderReportView();
        }

        void onBatteryUpdate(BatteryTest.Report rep) {
            if (session != this || rep == null) return;
            activeBatteryReport = rep;
            summaryText = rep.text;
            ui.removeCallbacks(timeout);
            ui.postDelayed(timeout, 15000);
            setStatusText(rep.headline());
            renderReportView();
        }

        void onReadinessAssistUpdate(ReadinessAssistant.Report rep) {
            if (session != this || rep == null) return;
            activeReadinessAssist = rep;
            summaryText = rep.text;
            ui.removeCallbacks(timeout);
            ui.postDelayed(timeout, 20000);
            setStatusText(rep.headline);
            renderReportView();
        }

        void onEnhancedEngineUpdate(EnhancedEngineScan.Report rep) {
            if (session != this || rep == null) return;
            activeEnhancedEngine = rep;
            summaryText = rep.text;
            if (rep.hadFreshReplies) {
                ui.removeCallbacks(timeout);
                ui.postDelayed(timeout, 25000);
            }
            setStatusText(rep.headline());
            renderReportView();
        }

        void onEtacsLiveUpdate(EtacsLiveData.Report rep) {
            if (session != this || rep == null) return;
            activeEtacsLive = rep;
            summaryText = rep.text;
            if (rep.hadFreshReplies) {
                ui.removeCallbacks(timeout);
                ui.postDelayed(timeout, 25000);
            }
            setStatusText(rep.headline());
            renderReportView();
        }

        void progress(String text) {
            if (session != this) return;
            if (isLiveMode(mode) && (text.contains("\nLive ") || text.contains("\nLive Extended ")
                    || text.contains("\nLive Diesel ") || text.contains("\nLive Custom "))) {
                ui.removeCallbacks(timeout);
                ui.postDelayed(timeout, (mode == Mode.LIVE_EXTENDED || mode == Mode.LIVE_DIESEL) ? 25000 : 15000);
                setStatusText(mode == Mode.LIVE_DIESEL
                        ? "Live 1.8L DI-DC Diesel & Turbo · Boost, Rail, EGR, DPF"
                        : (mode == Mode.LIVE_CUSTOM
                        ? "Live Custom · " + customPids.size() + " selected PIDs"
                        : (mode == Mode.LIVE_EXTENDED
                        ? "Live Extended · engine & diesel sensors"
                        : "Live · sequential readings")));
            } else if ((mode == Mode.HEALTH_SCAN || mode == Mode.INSPECTION_REPORT)
                    && (text.contains("Scanning ECU ") || text.contains("Step "))) {
                setStatusText(mode == Mode.INSPECTION_REPORT
                        ? "Complete vehicle inspection in progress…"
                        : "Multi-ECU read-only scan in progress…");
            }
            summaryText = text;
            // Live telemetry, 4 Hz battery test, readiness assistant, and live Mode 21 render via dedicated callbacks (#57).
            boolean dedicatedLive = isLiveMode(mode) || mode == Mode.BATTERY_TEST || mode == Mode.READINESS_ASSIST
                    || (mode == Mode.DIESEL_ENHANCED_LIVE && activeEnhancedEngine != null)
                    || (mode == Mode.ETACS_LIVE_DATA && activeEtacsLive != null);
            if (showRawLog || !dedicatedLive) {
                renderReportView();
            }
        }

        void message(String text) {
            ui.post(() -> { if (session == this) setStatusText(text); });
        }

        @Override public void run() {
            workerThread = Thread.currentThread();
            String result = null;
            Etacs.Capture cap = null;
            MultiEcuScan.Report health = null;
            ObdReadiness.Report readiness = null;
            ObdVehicleInfo.Report vehicleInfo = null;
            BatteryTest.Report battery = null;
            AdapterProfiler.Report adapterProfile = null;
            InspectionReport.Report inspection = null;
            ReadinessAssistant.Report readinessAssist = null;
            EnhancedEngineScan.Report enhancedEngine = null;
            EtacsLiveData.Report etacsLive = null;
            VehicleCheck.TelemetryFrame telemetry = null;
            try {
                socket = device.createRfcommSocketToServiceRecord(SPP);
                if (cancelled) {
                    result = pendingStopMsg != null ? pendingStopMsg : "Check cancelled.";
                } else {
                    socket.connect();
                    linked = true;
                    if (cancelled) {
                        result = pendingStopMsg != null ? pendingStopMsg : "Check cancelled.";
                    } else {
                        message("Waiting for Bluetooth startup messages…");
                        InputStream in = socket.getInputStream();
                        Probe.settle(in);
                        if (cancelled) {
                            result = pendingStopMsg != null ? pendingStopMsg : "Check cancelled.";
                        } else {
                            OutputStream out = socket.getOutputStream();
                            Probe.Display display = text -> ui.post(() -> progress(text));
                            if (mode == Mode.ADAPTER) {
                                message("Reading adapter…");
                                result = Probe.run(in, out, display, () -> cancelled).summary();
                            } else {
                                message(mode == Mode.HEALTH_SCAN ? "Connecting for read-only multi-ECU scan…"
                                        : (mode == Mode.INSPECTION_REPORT ? "Running 4-step vehicle inspection report…"
                                        : (mode == Mode.DIESEL_ENHANCED ? "Probing curated 4N13 Mode 21 blocks (read-only)…"
                                        : (mode == Mode.DIESEL_ENHANCED_SWEEP ? "Running 4N13 Mode 21 full discovery (21 00–21 FF)…"
                                        : (mode == Mode.DIESEL_ENHANCED_LIVE ? "Starting 4N13 Mode 21 live byte/bit watch…"
                                        : (mode == Mode.ETACS_LIVE_DATA ? "Starting ETACS Mode 21 live switch monitor…"
                                        : (mode == Mode.BODY_STATUS_SCAN ? "Scanning ETACS & companion body modules (read-only)…"
                                        : (mode == Mode.ADAPTER_BENCH ? "Profiling ELM327 AT capabilities & latency…"
                                        : (mode == Mode.READINESS ? "Reading emissions readiness & freeze frame…"
                                        : (mode == Mode.READINESS_ASSIST ? "Starting live drive-cycle readiness assistant…"
                                        : (mode == Mode.VEHICLE_INFO ? "Reading Mode 09 VIN, CALID, CVN & IPT…"
                                        : (mode == Mode.BATTERY_TEST ? "Starting battery & alternator voltage test…"
                                        : "Checking adapter and reading vehicle…"))))))))))));
                                VehicleCheck check = new VehicleCheck(in, out, display, () -> cancelled);
                                check.setTimedOutCheck(() -> timedOut);
                                check.setExchangeObserver(new VehicleCheck.ExchangeObserver() {
                                    @Override public void onExchangeStart(String command) {
                                        ui.removeCallbacks(exchangeWatchdog);
                                        ui.postDelayed(exchangeWatchdog, EXCHANGE_WATCHDOG_MS);
                                    }
                                    @Override public void onExchangeEnd(String command) {
                                        ui.removeCallbacks(exchangeWatchdog);
                                    }
                                });
                                if (!customPids.isEmpty()) check.setCustomLivePids(customPids);
                                check.setTelemetryListener(frame -> ui.post(() -> onTelemetry(frame)));
                                check.setBatteryListener(rep -> ui.post(() -> onBatteryUpdate(rep)));
                                check.setReadinessAssistListener(rep -> ui.post(() -> onReadinessAssistUpdate(rep)));
                                check.setEnhancedEngineListener(rep -> ui.post(() -> onEnhancedEngineUpdate(rep)));
                                check.setEtacsLiveListener(rep -> ui.post(() -> onEtacsLiveUpdate(rep)));
                                result = check.run(mode);
                                adapterInfo = check.lastAdapterInfo();
                                cap = check.lastCapture();
                                health = check.lastHealthReport();
                                readiness = check.lastReadiness();
                                vehicleInfo = check.lastVehicleInfo();
                                battery = check.lastBatteryReport();
                                adapterProfile = check.lastAdapterProfile();
                                inspection = check.lastInspectionReport();
                                readinessAssist = check.lastReadinessAssist();
                                enhancedEngine = check.lastEnhancedEngineReport();
                                etacsLive = check.lastEtacsLiveReport();
                                telemetry = check.lastTelemetry();
                            }
                        }
                    }
                }
            } catch (IOException | SecurityException e) {
                if (stopping && pendingStopMsg != null) {
                    result = pendingStopMsg;
                } else {
                    result = linked ? "Incomplete reply. Check power and try again." :
                            "Could not open a Classic serial connection. Check pairing and close other OBD apps.";
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                result = stopping && pendingStopMsg != null ? pendingStopMsg : "Check interrupted. Please retry.";
            } catch (RuntimeException e) {
                result = stopping && pendingStopMsg != null
                        ? pendingStopMsg
                        : "Check stopped: unexpected error (" + e.getClass().getSimpleName() + ").";
            } finally {
                ui.removeCallbacks(exchangeWatchdog);
                close();
                final String message = (stopping && pendingStopMsg != null && (result == null || result.isEmpty()))
                        ? pendingStopMsg
                        : (result == null || result.isEmpty() ? "Check ended unexpectedly." : result);
                final Etacs.Capture finalCap = cap;
                final MultiEcuScan.Report finalHealth = health;
                final ObdReadiness.Report finalReadiness = readiness;
                final ObdVehicleInfo.Report finalVehicleInfo = vehicleInfo;
                final BatteryTest.Report finalBattery = battery;
                final AdapterProfiler.Report finalAdapterProfile = adapterProfile;
                final InspectionReport.Report finalInspection = inspection;
                final ReadinessAssistant.Report finalReadinessAssist = readinessAssist;
                final EnhancedEngineScan.Report finalEnhancedEngine = enhancedEngine;
                final EtacsLiveData.Report finalEtacsLive = etacsLive;
                final VehicleCheck.TelemetryFrame finalTelemetry = telemetry;
                ui.post(() -> stop(message, finalCap, null, finalHealth, finalReadiness,
                        finalTelemetry, finalVehicleInfo, finalBattery,
                        finalAdapterProfile, finalInspection, finalReadinessAssist,
                        finalEnhancedEngine, finalEtacsLive));
            }
        }
    }
}
