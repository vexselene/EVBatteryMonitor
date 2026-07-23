package com.vex.evbatterymonitor;

import android.Manifest;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;
import android.view.View;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.lifecycle.ViewModelProvider;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.vex.evbatterymonitor.data.datasource.BluetoothDataSource;
import com.vex.evbatterymonitor.data.model.DeviceStatus;
import com.vex.evbatterymonitor.data.repository.DeviceRepository;
import com.vex.evbatterymonitor.ui.main.MainViewModel;
import com.vex.evbatterymonitor.ui.main.MainViewModelFactory;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

public class MainActivity extends AppCompatActivity {

    private static final String TAG                  = "MainActivity";
    private static final int    PERMISSION_REQ_CODE  = 1;
    private static final String ESP32_MAC = "88:57:21:E0:83:22"; // ← Use MAC shown in Serial Monitor

    private MainViewModel      viewModel;
    private BluetoothDataSource dataSource;

    // Views
    private TextView         connectionStatusText;
    private TextView         statusText;
    private TextView         modeText;
    private MaterialCardView statusCard;
    private View             batteryLed;
    private View             compartmentLed;
    private TextView         batteryStatusText;
    private TextView         compartmentStatusText;
    private TextView         distanceText;
    private ProgressBar      distanceBar;
    private TextView         logText;
    private ScrollView       logScroll;
    private MaterialButton   btnMaintenance;
    private MaterialButton   btnArmed;
    private TextView         btnClearLog;

    // ─────────────────────────────────────────────────────────────────────────
    // Lifecycle
    // ─────────────────────────────────────────────────────────────────────────

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        bindViews();
        setupButtons();

        if (!checkBluetoothAvailable()) return;
        if (hasAllPermissions()) {
            ensureBondedThenConnect();
        } else {
            requestPermissions();
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (dataSource != null) {
            dataSource.disconnect();
            dataSource = null;
        }
    }

    // ─────────────────────────────────────────────────────────────────────────
    // View binding
    // ─────────────────────────────────────────────────────────────────────────

    private void bindViews() {
        connectionStatusText  = findViewById(R.id.connectionStatusText);
        statusText            = findViewById(R.id.statusText);
        modeText              = findViewById(R.id.modeText);
        statusCard            = findViewById(R.id.statusCard);
        batteryLed            = findViewById(R.id.batteryLed);
        compartmentLed        = findViewById(R.id.compartmentLed);
        batteryStatusText     = findViewById(R.id.batteryStatusText);
        compartmentStatusText = findViewById(R.id.compartmentStatusText);
        distanceText          = findViewById(R.id.distanceText);
        distanceBar           = findViewById(R.id.distanceBar);
        logText               = findViewById(R.id.logText);
        logScroll             = findViewById(R.id.logScroll);
        btnMaintenance        = findViewById(R.id.btnMaintenance);
        btnArmed              = findViewById(R.id.btnArmed);
        btnClearLog           = findViewById(R.id.btnClearLog);
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Connection bootstrap
    // ─────────────────────────────────────────────────────────────────────────

    /**
     * Ensure the ESP32 is bonded before connecting.
     * ESP32 SPP often refuses RFCOMM if not bonded.
     */
    @SuppressWarnings("MissingPermission")
    private void ensureBondedThenConnect() {
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        if (adapter == null) return;

        BluetoothDevice device = adapter.getRemoteDevice(ESP32_MAC);

        if (device.getBondState() == BluetoothDevice.BOND_BONDED) {
            Log.d(TAG, "Device already bonded");
            startConnection();
            return;
        }

        Log.d(TAG, "Device not bonded, creating bond...");
        addLog("Pairing with ESP32…");

        boolean bonding = device.createBond();
        if (!bonding) {
            addLog("Bonding failed — try pairing in Settings");
            toast("Please pair with EVBatteryMonitor in Bluetooth Settings");
            return;
        }

        // Poll for bonding completion (up to 10 seconds)
        executor.execute(() -> {
            int waited = 0;
            while (waited < 10000) {
                if (device.getBondState() == BluetoothDevice.BOND_BONDED) {
                    runOnUiThread(() -> {
                        addLog("Paired successfully");
                        startConnection();
                    });
                    return;
                }
                try { Thread.sleep(200); } catch (InterruptedException e) { break; }
                waited += 200;
            }
            runOnUiThread(() -> {
                addLog("Pairing timeout — check Bluetooth Settings");
                toast("Pairing timed out. Pair manually in Settings.");
            });
        });
    }

    private final java.util.concurrent.ExecutorService executor =
            java.util.concurrent.Executors.newSingleThreadExecutor();

    private void startConnection() {
        dataSource = new BluetoothDataSource();
        dataSource.setContext(this);

        DeviceRepository        repo    = new DeviceRepository(dataSource);
        MainViewModelFactory    factory = new MainViewModelFactory(repo);
        viewModel = new ViewModelProvider(this, factory).get(MainViewModel.class);

        observeConnection();
        observeAuth();
        observeSensorData();

        addLog("Connecting to ESP32…");
        dataSource.connectToDevice(ESP32_MAC);
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Observers
    // ─────────────────────────────────────────────────────────────────────────

    private void observeConnection() {
        dataSource.getConnectionStatus().observe(this, connected -> {
            if (connected == null) return;
            if (connected) {
                setConnectedBadge(true);
                addLog("Socket connected — authenticating…");
            } else {
                setConnectedBadge(false);
                addLog("Disconnected from ESP32");
            }
        });
    }

    private void observeAuth() {
        dataSource.getAuthStatus().observe(this, status -> {
            if (status == null) return;
            Log.d(TAG, "Auth status: " + status);

            switch (status) {
                case "CONNECTING":
                    addLog("Connecting to ESP32…");
                    break;

                case "AUTHENTICATING":
                    addLog("Sending auth token…");
                    break;

                case "AUTH_SUCCESS":
                    addLog("Authenticated ✓");
                    break;

                case "AUTH_PAIRED":
                    addLog("First pair complete — device locked to this app ✓");
                    toast("Paired! This device is now locked to your app.");
                    break;

                case "AUTH_FAILED":
                    addLog("Auth failed — token mismatch. Re-pair ESP32 if needed.");
                    toast("Authentication failed. Reset ESP32 to re-pair.");
                    setConnectedBadge(false);
                    break;

                case "AUTH_LOCKOUT":
                    addLog("Auth lockout — too many failed attempts. Reset ESP32.");
                    toast("Locked out! Reset the ESP32 to clear lockout.");
                    setConnectedBadge(false);
                    break;

                case "NOT_AUTHORIZED":
                    addLog("Command blocked — not authenticated.");
                    break;
            }
        });
    }

    private void observeSensorData() {
        viewModel.getDeviceStatus().observe(this, this::updateSensorUI);
    }

    // ─────────────────────────────────────────────────────────────────────────
    // UI updates
    // ─────────────────────────────────────────────────────────────────────────

    private void setConnectedBadge(boolean connected) {
        if (connected) {
            connectionStatusText.setText("● Connected");
            connectionStatusText.setTextColor(0xFF16A34A);
        } else {
            connectionStatusText.setText("● Disconnected");
            connectionStatusText.setTextColor(0xFFEF4444);
        }
    }

    private void updateSensorUI(DeviceStatus status) {
        if (status == null) {
            Log.w(TAG, "updateSensorUI: null status");
            return;
        }
        Log.d(TAG, "UI update: battery=" + status.isBatteryPresent() +
                " dist=" + status.getDistanceCm() +
                " mode=" + status.getMode());

        statusText.setText(status.getStatusText());
        statusCard.setCardBackgroundColor(status.getStatusColor());

        String mode = status.getMode();
        switch (mode) {
            case "ARMED":
                modeText.setText("Armed");
                modeText.setBackgroundResource(R.drawable.bg_pill_green);
                modeText.setTextColor(0xFF15803D);
                break;
            case "MAINTENANCE":
                modeText.setText("Maintenance");
                modeText.setBackgroundResource(R.drawable.bg_pill_amber);
                modeText.setTextColor(0xFF92400E);
                break;
            case "ALARM":
                modeText.setText("Alarm");
                modeText.setBackgroundResource(R.drawable.bg_pill_red);
                modeText.setTextColor(0xFF991B1B);
                break;
            default:
                modeText.setText(mode);
                modeText.setBackgroundResource(R.drawable.bg_pill_green);
                modeText.setTextColor(0xFF6B7280);
        }

        if (status.isBatteryPresent()) {
            batteryLed.setBackgroundResource(R.drawable.shape_dot_green);
            batteryStatusText.setText("Present");
            batteryStatusText.setTextColor(0xFF111318);
        } else {
            batteryLed.setBackgroundResource(R.drawable.shape_dot_red);
            batteryStatusText.setText("Missing");
            batteryStatusText.setTextColor(0xFFDC2626);
        }

        if (status.isCompartmentClosed()) {
            compartmentLed.setBackgroundResource(R.drawable.shape_dot_green);
            compartmentStatusText.setText("Closed");
            compartmentStatusText.setTextColor(0xFF111318);
        } else {
            compartmentLed.setBackgroundResource(R.drawable.shape_dot_red);
            compartmentStatusText.setText("Open");
            compartmentStatusText.setTextColor(0xFFDC2626);
        }

        float dist = status.getDistanceCm();
        distanceText.setText(String.format(Locale.getDefault(), "%.1f cm", dist));
        distanceBar.setProgress(Math.min((int)(dist * 2), 100));
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Buttons
    // ─────────────────────────────────────────────────────────────────────────

    private void setupButtons() {
        btnMaintenance.setOnClickListener(v -> sendCommand("MAINTENANCE", "Maintenance mode requested"));
        btnArmed.setOnClickListener(v ->       sendCommand("ARMED",       "Armed mode requested"));
        btnClearLog.setOnClickListener(v -> {
            logText.setText("");
            addLog("Log cleared");
        });
    }

    private void sendCommand(String command, String logMsg) {
        if (dataSource == null || !dataSource.isConnected()) {
            toast("Not connected to ESP32");
            addLog("Cannot send — not connected");
            return;
        }
        dataSource.sendCommand(command);
        addLog(logMsg);
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Log
    // ─────────────────────────────────────────────────────────────────────────

    private void addLog(String message) {
        String ts  = new SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(new Date());
        String cur = logText.getText().toString();
        logText.setText(ts + "  " + message + (cur.isEmpty() ? "" : "\n" + cur));
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Permissions
    // ─────────────────────────────────────────────────────────────────────────

    private String[] getRequiredPermissions() {
        List<String> perms = new ArrayList<>();

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            // Android 12+ (API 31+)
            perms.add(Manifest.permission.BLUETOOTH_CONNECT);
            perms.add(Manifest.permission.BLUETOOTH_SCAN);
        } else {
            // Android 11 and below
            perms.add(Manifest.permission.BLUETOOTH);
            perms.add(Manifest.permission.BLUETOOTH_ADMIN);
            perms.add(Manifest.permission.ACCESS_FINE_LOCATION);
            perms.add(Manifest.permission.ACCESS_COARSE_LOCATION);
        }

        return perms.toArray(new String[0]);
    }

    private boolean hasAllPermissions() {
        for (String p : getRequiredPermissions()) {
            if (ContextCompat.checkSelfPermission(this, p) != PackageManager.PERMISSION_GRANTED)
                return false;
        }
        return true;
    }

    private void requestPermissions() {
        ActivityCompat.requestPermissions(this, getRequiredPermissions(), PERMISSION_REQ_CODE);
    }

    @Override
    public void onRequestPermissionsResult(int code, @NonNull String[] perms, @NonNull int[] results) {
        super.onRequestPermissionsResult(code, perms, results);
        if (code != PERMISSION_REQ_CODE) return;

        boolean allGranted = true;
        for (int r : results) if (r != PackageManager.PERMISSION_GRANTED) { allGranted = false; break; }

        if (allGranted) {
            addLog("Permissions granted");
            ensureBondedThenConnect();
        } else {
            addLog("Permissions denied — Bluetooth unavailable");
            toast("Bluetooth permissions are required.");
        }
    }

    private boolean checkBluetoothAvailable() {
        if (BluetoothAdapter.getDefaultAdapter() != null) return true;
        toast("Bluetooth not supported on this device");
        connectionStatusText.setText("● BT Not Supported");
        connectionStatusText.setTextColor(0xFFEF4444);
        return false;
    }
}