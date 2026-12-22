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
import java.io.IOException;
import java.util.*;

public final class MainActivity extends Activity {
    private static final UUID SPP = UUID.fromString("00001101-0000-1000-8000-00805f9b34fb");
    private static final int NAVY = 0xff102d3b, TEAL = 0xff006857, GRAY = 0xff465e68;
    private static final String PERMISSION = Manifest.permission.BLUETOOTH_CONNECT;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final List<BluetoothDevice> devices = new ArrayList<>();
    private LinearLayout column;
    private TextView status, report;
    private Button action, copy, settings;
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
        ScrollView scroll = new ScrollView(this);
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
        label("DIAMOND CONTROLLER   /   2012 ASX", 12, TEAL, true, 0);
        label("Adapter check", 30, NAVY, true, 4);
        label("Park first. Power on the Bluetooth Classic adapter, pair it in Android settings and close other OBD apps.", 16, GRAY, false, 8);
        label("Paired device", 15, NAVY, true, 22);
        picker = new Spinner(this);
        picker.setMinimumHeight(dp(52)); picker.setBackground(panel(Color.WHITE));
        picker.setPrompt("Choose your OBD adapter");
        add(picker, 6);
        action = button("Check adapter", true, v -> startOrCancel());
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
            cm.setPrimaryClip(ClipData.newPlainText("Diamond Controller adapter check", status.getText()+"\n"+report.getText()));
            if (Build.VERSION.SDK_INT < 33) Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show();
        });
        label("Adapter queries only. No ETACS access or mirror changes. A version string cannot prove compatibility.", 14, GRAY, false, 16);
        showReport(saved == null ? "" : saved.getString("report", ""));
        if (saved != null) status.setText(saved.getString("status", ""));
    }

    private void showReport(String text) {
        report.setText(text);
        int visibility = text.isEmpty() ? View.GONE : View.VISIBLE;
        report.setVisibility(visibility); copy.setVisibility(visibility);
    }
    @Override protected void onSaveInstanceState(Bundle b) {
        b.putString("report", report.getText().toString());
        b.putString("status", session == null ? status.getText().toString() : "Check interrupted. Please retry.");
        super.onSaveInstanceState(b);
    }
    @Override protected void onResume() {
        super.onResume();
        if (session == null) refresh();
    }
    private void refresh() {
        permissionNeeded = Build.VERSION.SDK_INT >= 31 && checkSelfPermission(PERMISSION) != PackageManager.PERMISSION_GRANTED;
        picker.setVisibility(View.GONE);
        action.setText(permissionNeeded ? "Allow nearby devices" : "Check adapter");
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
            if (report.length() == 0) status.setText("Select only your OBD adapter.");
        } catch (SecurityException e) {
            action.setEnabled(false); status.setText("Allow Nearby devices in app settings and reopen.");
        }
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] grants) {
        super.onRequestPermissionsResult(code, permissions, grants);
        if (code == 1) refresh();
    }
    private void startOrCancel() {
        if (session != null) {session.stop("Check cancelled."); return;}
        if (permissionNeeded) {requestPermissions(new String[]{PERMISSION}, 1); return;}
        int index = picker.getSelectedItemPosition() - 1;
        if (index < 0 || index >= devices.size()) {status.setText("Choose your OBD adapter first."); return;}
        showReport("");
        session = new Session(devices.get(index));
        picker.setEnabled(false); settings.setEnabled(false); action.setText("Cancel");
        status.setText("Connecting over serial Bluetooth…");
        ui.postDelayed(session.timeout, 20000);
        new Thread(session, "adapter-check").start();
    }
    @Override protected void onStop() {
        if (session != null) session.stop("Check interrupted. Please retry.");
        super.onStop();
    }

    private final class Session implements Runnable {
        final BluetoothDevice device;
        volatile BluetoothSocket socket;
        volatile boolean cancelled;
        final Runnable timeout = () -> stop("Timed out. Check power and close other OBD apps.");
        Session(BluetoothDevice d) {device = d;}
        void close() {
            BluetoothSocket s = socket;
            if (s != null) try {s.close();} catch (IOException ignored) {}
        }
        void stop(String message) {
            if (session != this) return;
            session = null; cancelled = true;
            ui.removeCallbacks(timeout);
            new Thread(this::close).start();
            action.setText("Check adapter"); settings.setEnabled(true); picker.setEnabled(true);
            status.setText(message);
        }
        public void run() {
            String result;
            boolean linked = false;
            try {
                socket = device.createRfcommSocketToServiceRecord(SPP);
                if (cancelled) return;
                socket.connect();
                linked = true;
                if (cancelled) return;
                ui.post(() -> {if (session == this) status.setText("Reading adapter…");});
                boolean known = Probe.run(socket.getInputStream(),socket.getOutputStream(),
                    text -> ui.post(() -> {if (session == this) showReport(text);}));
                result = known ? "Adapter replied with a familiar ID." : "Check complete. Unrecognized ID.";
            } catch (IOException | SecurityException e) {
                result = linked ? "Incomplete reply. Check power and try again." :
                    "Could not open a Classic serial connection. Check pairing and close other OBD apps.";
            } finally {close();}
            final String message = result;
            ui.post(() -> stop(message));
        }
    }
}
