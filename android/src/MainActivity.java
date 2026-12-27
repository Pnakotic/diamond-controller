package app.asx.adaptercheck;

import android.Manifest;
import android.app.Activity;
import android.bluetooth.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.os.*;
import android.provider.Settings;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import app.asx.adaptercheck.VehicleCheck.Mode;
import java.util.*;

public final class MainActivity extends Activity {
    private static final UUID SPP = UUID.fromString("00001101-0000-1000-8000-00805f9b34fb");
    private static final int NAVY = 0xff102d3b, TEAL = 0xff006857, GRAY = 0xff465e68;
    private static final String PERMISSION = Manifest.permission.BLUETOOTH_CONNECT;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final List<BluetoothDevice> devices = new ArrayList<>();
    private LinearLayout column;
    private TextView status, report;
    private Button action, copy, settings, save, compare;
    private ScrollView scroll;
    private final List<Button> actions = new ArrayList<>();
    private String started = "", reportStatus = "", pendingExport;
    private Spinner picker;
    private Session session;
    private boolean permissionNeeded;
    private int dp(int n) {return Math.round(n * getResources().getDisplayMetrics().density);}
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
    private Button button(String text, boolean primary, View.OnClickListener listener) {
        Button b = new Button(this);
        b.setAllCaps(false); b.setText(text); b.setTextSize(16); b.setMinHeight(dp(50));
        b.setTextColor(primary ? Color.WHITE : TEAL);
        b.setBackground(panel(primary ? TEAL : 0xffdef2ed));
        b.setOnClickListener(listener);
        add(b, 10);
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
        label("DIAMOND CONTROLLER   /   0.8.1", 12, TEAL, true, 0);
        label("ASX diagnostics", 30, NAVY, true, 4);
        label("Park safely and close other OBD apps. Switch the ignition on for vehicle readings.", 16, GRAY, false, 8);
        label("Paired device", 15, NAVY, true, 22);
        picker = new Spinner(this);
        picker.setMinimumHeight(dp(52)); picker.setBackground(panel(Color.WHITE));
        picker.setPrompt("Choose your OBD adapter");
        add(picker, 6);
        action = button("Check adapter only", true, v -> startOrCancel(Mode.ADAPTER));
        actions.add(button("Read snapshot", false, v -> startOrCancel(Mode.SNAPSHOT)));
        actions.add(button("Start live", false, v -> startOrCancel(Mode.LIVE)));
        actions.add(button("Read stored codes", false, v -> startOrCancel(Mode.CODES)));
        actions.add(button("Identify ETACS", false, v -> confirmEtacs(Mode.ETACS)));
        actions.add(button("Read ETACS custom data", false, v -> confirmEtacs(Mode.CUSTOM)));
        settings = button("Bluetooth settings", false, v -> {
            try {startActivity(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS));}
            catch (ActivityNotFoundException e) {status.setText("Open Bluetooth settings on your phone.");}
        });
        status = label("", 16, NAVY, true, 18);
        report = label("", 15, 0xffb3f6e5, false, 10);
        report.setTypeface(Typeface.MONOSPACE);
        report.setPadding(dp(16),dp(16),dp(16),dp(16));
        report.setBackground(panel(NAVY));
        report.setTextIsSelectable(true);
        copy = button("Copy results", false, v -> {
            ClipboardManager cm = getSystemService(ClipboardManager.class);
            cm.setPrimaryClip(ClipData.newPlainText("Diamond Controller 0.8.1", reportText()));
            if (Build.VERSION.SDK_INT < 33) Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show();
        });
        save = button("Save text report", false, v -> chooseFile(false));
        compare = button("Compare with saved report", false, v -> chooseFile(true));
        label("Read-only diagnostics. No clearing, coding or mirror changes.", 14, GRAY, false, 16);
        if (saved != null) {
            started = saved.getString("started", "");
            reportStatus = saved.getString("reportStatus", "");
            pendingExport = saved.getString("pendingExport");
        }
        showReport(saved == null ? "" : saved.getString("report", ""));
        if (saved != null) status.setText(saved.getString("status", ""));
    }

    private void showReport(String text) {
        report.setText(text);
        report.setVisibility(text.isEmpty() ? View.GONE : View.VISIBLE);
        int visibility = session != null || text.isEmpty() ? View.GONE : View.VISIBLE;
        save.setVisibility(visibility);
        compare.setVisibility(visibility == View.VISIBLE && CustomComparison.supported(text) ? View.VISIBLE : View.GONE);
        copy.setVisibility(visibility);
    }
    @Override protected void onSaveInstanceState(Bundle b) {
        b.putString("started", started);
        b.putString("reportStatus", session == null ? reportStatus : interruption());
        b.putString("pendingExport", pendingExport);
        b.putString("report", report.getText().toString());
        b.putString("status", session == null ? status.getText().toString() : interruption());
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
            status.setText("Access is needed to list paired devices and connect. If denied, allow Nearby devices in app settings.");
            return;
        }
        try {
            BluetoothAdapter adapter = getSystemService(BluetoothManager.class).getAdapter();
            if (adapter == null || !adapter.isEnabled()) {
                status.setText("Turn on Bluetooth in settings."); action.setEnabled(false); return;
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
                labels.add((name == null ? "Unnamed" : name) + "  ·  " + address.substring(address.length()-5));
                devices.add(d);
            }
            if (devices.isEmpty()) {
                action.setEnabled(false);
                status.setText("No paired Classic devices. Pair the adapter in Bluetooth settings. BLE-only adapters need a different test.");
                return;
            }
            ArrayAdapter<String> list = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, labels);
            list.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
            picker.setAdapter(list);
            picker.setSelection(devices.indexOf(previous)+1);
            picker.setVisibility(View.VISIBLE);
            vehicleActions(true);
            if (report.length() == 0 && session == null) status.setText("Select only your OBD adapter.");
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

    private String reportText() {
        return "Diamond Controller 0.8.1\nStarted " + started + "\n" + reportStatus + "\n" + report.getText();
    }

    private void chooseFile(boolean reading) {
        Intent pickerIntent = new Intent(reading ? Intent.ACTION_OPEN_DOCUMENT : Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE).setType("text/plain");
        if (!reading) {
            pendingExport = reportText();
            String date = new java.text.SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date());
            pickerIntent.putExtra(Intent.EXTRA_TITLE, "Diamond-Controller-" + date + ".txt");
        }
        try { startActivityForResult(pickerIntent, reading ? 3 : 2); }
        catch (ActivityNotFoundException e) {
            pendingExport = null;
            Toast.makeText(this, "No file picker available. Use Copy results.", Toast.LENGTH_LONG).show();
        }
    }

    private void notifyUser(String message) {
        ui.post(() -> Toast.makeText(this, message, Toast.LENGTH_LONG).show());
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != 2 && request != 3) return;
        String export = pendingExport;
        pendingExport = null;
        if (result != RESULT_OK || data == null || data.getData() == null) return;
        android.net.Uri uri = data.getData();
        String current = report.getText().toString();
        new Thread(() -> {
            try {
                if (request == 2 && export != null) {
                    try (OutputStream out = getContentResolver().openOutputStream(uri, "wt")) {
                        if (out == null) throw new IOException();
                        out.write(export.getBytes(StandardCharsets.UTF_8));
                    }
                    notifyUser("Report saved");
                } else if (request == 3) {
                    StringBuilder text = new StringBuilder();
                    try (InputStream input = getContentResolver().openInputStream(uri)) {
                        if (input == null) throw new IOException();
                        Reader reader = new InputStreamReader(input, StandardCharsets.UTF_8);
                        char[] buf = new char[1024];
                        int n;
                        while ((n = reader.read(buf)) != -1) {
                            if (text.length() + n > 8192) throw new IOException();
                            text.append(buf, 0, n);
                        }
                    }
                    String diff = CustomComparison.compare(text.toString(), current);
                    ui.post(() -> {
                        if (session == null && current.contentEquals(report.getText())) showReport(diff);
                    });
                }
            } catch (IOException | RuntimeException e) {
                notifyUser(request == 2 ? "Could not save report. Try another location." :
                        "Choose a complete 25-byte Diamond Controller report from this ASX.");
            }
        }, "report-file").start();
    }

    private void confirmEtacs(Mode mode) {
        if (picker.getSelectedItemPosition() <= 0) {
            status.setText("Choose your OBD adapter first.");
            return;
        }
        boolean custom = mode == Mode.CUSTOM;
        new android.app.AlertDialog.Builder(this)
                .setTitle(custom ? "Read custom data" : "Identify ETACS")
                .setMessage("Park with the parking brake on, ignition ON and engine off. Keep the car stationary.\n\n"
                    + (custom ? "This experimental check confirms the 8637A644-B profile and compares two reads. The mirror setting is still undecoded. No settings will change."
                    : "Read the module and software identifiers only. No settings will change."))
                .setNegativeButton("Cancel", null)
                .setPositiveButton(custom ? "Read data" : "Read ID", (dialog, which) -> startOrCancel(mode))
                .show();
    }

    private void startOrCancel(Mode mode) {
        if (session != null) {
            session.stop(session.mode == Mode.LIVE ? "Live stopped." : "Check cancelled.");
            return;
        }
        if (permissionNeeded) { requestPermissions(new String[]{PERMISSION}, 1); return; }
        int index = picker.getSelectedItemPosition() - 1;
        if (index < 0 || index >= devices.size()) { status.setText("Choose your OBD adapter first."); return; }
        started = VehicleCheck.timestamp();
        reportStatus = "";
        session = new Session(devices.get(index), mode);
        showReport("");
        scroll.setKeepScreenOn(true);
        vehicleActions(false);
        settings.setVisibility(View.GONE);
        picker.setVisibility(View.GONE);
        action.setText(mode == Mode.LIVE ? "Stop live" : "Cancel");
        scroll.scrollTo(0, 0);
        status.setText("Connecting over serial Bluetooth…");
        ui.postDelayed(session.timeout, mode == Mode.ADAPTER ? 20000 : 35000);
        new Thread(session, "adapter-check").start();
    }

    private String interruption() {
        return session != null && session.mode == Mode.LIVE
                ? "Live stopped when the screen closed. Last complete reading shown. Start live to reconnect."
                : "Check interrupted. Please retry.";
    }

    @Override protected void onStop() {
        if (session != null) session.stop(interruption());
        super.onStop();
    }

    private final class Session implements Runnable {
        final BluetoothDevice device;
        final Mode mode;
        volatile BluetoothSocket socket;
        volatile boolean cancelled;
        final Runnable timeout = () -> stop(Probe.Outcome.TIMEOUT.title + ". " + Probe.Outcome.TIMEOUT.advice);

        Session(BluetoothDevice device, Mode mode) { this.device = device; this.mode = mode; }

        void close() {
            BluetoothSocket s = socket;
            if (s != null) try { s.close(); } catch (IOException ignored) {}
        }

        void stop(String message) {
            if (session != this) return;
            session = null;
            cancelled = true;
            scroll.setKeepScreenOn(false);
            ui.removeCallbacks(timeout);
            new Thread(this::close).start();
            action.setText("Check adapter only");
            settings.setVisibility(View.VISIBLE);
            picker.setVisibility(View.VISIBLE);
            vehicleActions(true);
            reportStatus = message;
            showReport(report.getText().toString());
            status.setText(message);
        }

        void progress(String text) {
            if (session != this) return;
            if (mode == Mode.LIVE && text.contains("\nLive ")) {
                ui.removeCallbacks(timeout);
                ui.postDelayed(timeout, 15000);
                status.setText("Live · sequential readings");
            }
            showReport(text);
        }

        void message(String text) {
            ui.post(() -> { if (session == this) status.setText(text); });
        }

        @Override public void run() {
            String result;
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
                    result = new VehicleCheck(in, out, display, () -> cancelled).run(mode);
                }
            } catch (IOException | SecurityException e) {
                result = linked ? "Incomplete reply. Check power and try again." :
                        "Could not open a Classic serial connection. Check pairing and close other OBD apps.";
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                result = "Check interrupted. Please retry.";
            } finally { close(); }
            final String message = result;
            ui.post(() -> stop(message));
        }
    }
}
