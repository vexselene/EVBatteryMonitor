package com.vex.evbatterymonitor.ui.auth;

import android.Manifest;
import android.animation.Animator;
import android.animation.AnimatorSet;
import android.animation.ObjectAnimator;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.view.animation.AccelerateDecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import com.google.android.material.button.MaterialButton;
import com.vex.evbatterymonitor.EVBatteryApp;
import com.vex.evbatterymonitor.R;
import com.vex.evbatterymonitor.data.datasource.BluetoothDataSource;
import com.vex.evbatterymonitor.ui.main.MainActivity;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

public class AuthActivity extends AppCompatActivity {

    private static final String TAG = "AuthActivity";
    private static final int PERMISSION_REQ_CODE = 1;

    /** Pass false to land on the idle "Not connected" state instead of auto-connecting. */
    public static final String EXTRA_AUTO_CONNECT = "auto_connect";

    private BluetoothDataSource dataSource;

    // Views
    private View topBar;
    private FrameLayout authIconContainer;
    private View authIconCircle;
    private View authPulseRing1;
    private View authPulseRing2;
    private ImageView authStatusIcon;
    private TextView authTitleText;
    private TextView authSubtitleText;
    private MaterialButton btnAuthAction;
    private ScrollView authLogScroll;
    private TextView authLogText;
    private View authBottomSpacer;

    private enum UiMode { IDLE, PERMISSIONS_NEEDED, BT_UNAVAILABLE, CONNECTING, AUTHENTICATING, SUCCESS, FAILED, LOCKOUT }

    private UiMode currentMode = UiMode.IDLE;
    private boolean navigatedToDashboard = false;
    private final List<Animator> ringAnimators = new ArrayList<>();
    private final java.util.concurrent.ExecutorService bondExecutor =
            java.util.concurrent.Executors.newSingleThreadExecutor();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        setContentView(R.layout.activity_auth);

        dataSource = ((EVBatteryApp) getApplication()).getDataSource();

        bindViews();
        applyInsets();
        setupRetryButton();
        observeDataSource();

        boolean autoConnect = getIntent().getBooleanExtra(EXTRA_AUTO_CONNECT, true);
        Log.d(TAG, "onCreate: autoConnect=" + autoConnect
                + " isConnected=" + dataSource.isConnected()
                + " isAuthorized=" + dataSource.isAuthorized());

        if (autoConnect && dataSource.isConnected() && dataSource.isAuthorized()) {
            // Already authenticated (e.g. returning from a config change) — jump straight in.
            goToDashboard();
            return;
        }

        if (autoConnect) {
            beginConnectionFlow();
        } else {
            setUiMode(UiMode.IDLE, "Not connected", "Tap Connect to start a new session");
        }
    }

    private void bindViews() {
        topBar             = findViewById(R.id.authTopBar);
        authIconContainer  = findViewById(R.id.authIconContainer);
        authIconCircle     = findViewById(R.id.authIconCircle);
        authPulseRing1     = findViewById(R.id.authPulseRing1);
        authPulseRing2     = findViewById(R.id.authPulseRing2);
        authStatusIcon     = findViewById(R.id.authStatusIcon);
        authTitleText      = findViewById(R.id.authTitleText);
        authSubtitleText   = findViewById(R.id.authSubtitleText);
        btnAuthAction       = findViewById(R.id.btnAuthAction);
        authLogScroll       = findViewById(R.id.authLogScroll);
        authLogText         = findViewById(R.id.authLogText);
        authBottomSpacer     = findViewById(R.id.authBottomSpacer);
    }

    /** Pad for the status bar / camera cutout up top and the nav bar down below. */
    private void applyInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(topBar, (v, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars()
                    | WindowInsetsCompat.Type.displayCutout());
            v.setPadding(v.getPaddingLeft(), Math.max(bars.top, v.getPaddingTop()),
                    v.getPaddingRight(), v.getPaddingBottom());
            return insets;
        });
        ViewCompat.setOnApplyWindowInsetsListener(authBottomSpacer, (v, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            v.getLayoutParams().height = Math.max(bars.bottom, dpToPx(16));
            v.requestLayout();
            return insets;
        });
    }

    private int dpToPx(int dp) {
        return (int) (dp * getResources().getDisplayMetrics().density);
    }

    private void setupRetryButton() {
        btnAuthAction.setOnClickListener(v -> {
            if (currentMode == UiMode.PERMISSIONS_NEEDED) {
                requestPermissions();
            } else {
                addLog(currentMode == UiMode.IDLE ? "Starting connection…" : "Retrying connection…");
                beginConnectionFlow();
            }
        });
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Connection bootstrap (mirrors the flow that used to live in MainActivity)
    // ─────────────────────────────────────────────────────────────────────────

    private void beginConnectionFlow() {
        navigatedToDashboard = false;
        if (!checkBluetoothAvailable()) return;
        if (hasAllPermissions()) {
            ensureBondedThenConnect();
        } else {
            requestPermissions();
        }
    }

    @SuppressWarnings("MissingPermission")
    private void ensureBondedThenConnect() {
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        if (adapter == null) return;

        BluetoothDevice device = adapter.getRemoteDevice(EVBatteryApp.ESP32_MAC);

        if (device.getBondState() == BluetoothDevice.BOND_BONDED) {
            startConnection();
            return;
        }

        setUiMode(UiMode.CONNECTING, "Pairing with ESP32…", "Confirm pairing if prompted");
        addLog("Pairing with ESP32…");

        boolean bonding = device.createBond();
        if (!bonding) {
            addLog("Bonding failed — try pairing in Settings");
            setUiMode(UiMode.FAILED, "Pairing failed", "Pair manually in Bluetooth settings");
            toast("Please pair with the ESP32 in Bluetooth Settings");
            return;
        }

        bondExecutor.execute(() -> {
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
                setUiMode(UiMode.FAILED, "Pairing timed out", "Pair manually in Bluetooth settings");
                toast("Pairing timed out. Pair manually in Settings.");
            });
        });
    }

    private void startConnection() {
        setUiMode(UiMode.CONNECTING, getString(R.string.auth_title_connecting), EVBatteryApp.ESP32_MAC);
        addLog("Connecting to ESP32…");
        dataSource.connectToDevice(EVBatteryApp.ESP32_MAC);
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Observers
    // ─────────────────────────────────────────────────────────────────────────

    private void observeDataSource() {
        dataSource.getConnectionStatus().observe(this, connected -> {
            if (connected == null) return;
            if (connected) {
                addLog("Socket connected — authenticating…");
            } else if (!navigatedToDashboard) {
                addLog("Disconnected from ESP32");
            }
        });

        dataSource.getAuthStatus().observe(this, status -> {
            if (status == null) return;
            Log.d(TAG, "Auth status: " + status);

            switch (status) {
                case "CONNECTING":
                    addLog("Connecting to ESP32…");
                    setUiMode(UiMode.CONNECTING, getString(R.string.auth_title_connecting), EVBatteryApp.ESP32_MAC);
                    break;

                case "AUTHENTICATING":
                    addLog("Auth token sent…");
                    setUiMode(UiMode.AUTHENTICATING, getString(R.string.auth_title_authenticating), "Verifying with device");
                    break;

                case "AUTH_SUCCESS":
                    addLog("Auth success ✓");
                    setUiMode(UiMode.SUCCESS, getString(R.string.auth_title_success), "Loading live data…");
                    goToDashboardAfterDelay();
                    break;

                case "AUTH_PAIRED":
                    addLog("First pair complete — device locked to this app ✓");
                    setUiMode(UiMode.SUCCESS, getString(R.string.auth_title_success), "Device paired for future connections");
                    toast("Paired! This device is now locked to your app.");
                    goToDashboardAfterDelay();
                    break;

                case "CONNECT_FAILED":
                    addLog("Could not reach ESP32 — check it's powered on and in range");
                    setUiMode(UiMode.FAILED, "Connection failed", "ESP32 not reachable — check power & range");
                    break;

                case "AUTH_FAILED":
                    addLog("Auth failed — token mismatch. Re-pair ESP32 if needed.");
                    setUiMode(UiMode.FAILED, getString(R.string.auth_title_failed), "Token mismatch — reset ESP32 to re-pair");
                    toast("Authentication failed. Reset ESP32 to re-pair.");
                    break;

                case "AUTH_LOCKOUT":
                    addLog("Auth lockout — too many failed attempts. Reset ESP32.");
                    setUiMode(UiMode.LOCKOUT, getString(R.string.auth_title_lockout), "Reset the ESP32 to clear the lockout");
                    toast("Locked out! Reset the ESP32 to clear lockout.");
                    break;

                case "NOT_AUTHORIZED":
                    addLog("Command blocked — not authenticated.");
                    break;
            }
        });
    }

    // ─────────────────────────────────────────────────────────────────────────
    // UI state machine
    // ─────────────────────────────────────────────────────────────────────────

    private void setUiMode(UiMode mode, String title, String subtitle) {
        currentMode = mode;
        authTitleText.setText(title);
        authSubtitleText.setText(subtitle);

        switch (mode) {
            case CONNECTING:
            case AUTHENTICATING:
                setIcon(R.drawable.ic_bluetooth, null);
                btnAuthAction.setVisibility(View.GONE);
                startPulse();
                break;

            case SUCCESS:
                setIcon(R.drawable.ic_bluetooth, 0xFF16A34A);
                btnAuthAction.setVisibility(View.GONE);
                stopPulse();
                break;

            case FAILED:
                setIcon(R.drawable.ic_close, 0xFFDC2626);
                btnAuthAction.setText(R.string.btn_retry);
                btnAuthAction.setVisibility(View.VISIBLE);
                stopPulse();
                break;

            case LOCKOUT:
                setIcon(R.drawable.ic_close, 0xFFDC2626);
                btnAuthAction.setText(R.string.btn_retry);
                btnAuthAction.setVisibility(View.VISIBLE);
                stopPulse();
                break;

            case PERMISSIONS_NEEDED:
                setIcon(R.drawable.ic_bluetooth, 0xFFF59E0B);
                btnAuthAction.setText(R.string.btn_grant_permissions);
                btnAuthAction.setVisibility(View.VISIBLE);
                stopPulse();
                break;

            case BT_UNAVAILABLE:
                setIcon(R.drawable.ic_close, 0xFFDC2626);
                btnAuthAction.setVisibility(View.GONE);
                stopPulse();
                break;

            case IDLE:
            default:
                setIcon(R.drawable.ic_bluetooth, null);
                btnAuthAction.setText(R.string.btn_connect);
                btnAuthAction.setVisibility(View.VISIBLE);
                stopPulse();
                break;
        }
    }

    /** solidColor == null → neutral translucent circle. Otherwise a solid tinted circle. */
    private void setIcon(int iconRes, Integer solidColor) {
        authStatusIcon.setImageResource(iconRes);
        if (solidColor == null) {
            authIconCircle.setBackgroundResource(R.drawable.bg_logo_circle);
        } else {
            authIconCircle.setBackgroundResource(R.drawable.bg_circle_solid);
            GradientDrawable bg = (GradientDrawable) authIconCircle.getBackground().mutate();
            bg.setColor(solidColor);
        }
    }

    private void startPulse() {
        if (!ringAnimators.isEmpty()) return; // already running
        pulseRing(authPulseRing1, 0);
        pulseRing(authPulseRing2, 700);
    }

    private void pulseRing(View ring, long delay) {
        ring.setScaleX(0.75f);
        ring.setScaleY(0.75f);
        ring.setAlpha(0f);

        AnimatorSet set = new AnimatorSet();
        set.playTogether(
                ObjectAnimator.ofFloat(ring, View.SCALE_X, 0.75f, 1.5f),
                ObjectAnimator.ofFloat(ring, View.SCALE_Y, 0.75f, 1.5f),
                ObjectAnimator.ofFloat(ring, View.ALPHA, 0.5f, 0f));
        set.setDuration(1500);
        set.setStartDelay(delay);
        set.setInterpolator(new AccelerateDecelerateInterpolator());
        set.addListener(new Animator.AnimatorListener() {
            private boolean cancelled = false;
            @Override public void onAnimationStart(Animator animation) { cancelled = false; }
            @Override public void onAnimationCancel(Animator animation) { cancelled = true; }
            @Override public void onAnimationRepeat(Animator animation) {}
            @Override public void onAnimationEnd(Animator animation) {
                ringAnimators.remove(animation);
                if (!cancelled) pulseRing(ring, 0);
            }
        });
        set.start();
        ringAnimators.add(set);
    }

    private void stopPulse() {
        for (Animator a : new ArrayList<>(ringAnimators)) a.cancel();
        ringAnimators.clear();
        authPulseRing1.setAlpha(0f);
        authPulseRing2.setAlpha(0f);
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Navigation
    // ─────────────────────────────────────────────────────────────────────────

    private void goToDashboardAfterDelay() {
        if (navigatedToDashboard) return;
        navigatedToDashboard = true;
        new Handler(Looper.getMainLooper()).postDelayed(this::goToDashboard, 650);
    }

    private void goToDashboard() {
        if (isFinishing()) return;
        startActivity(new Intent(this, MainActivity.class));
        overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out);
        finish();
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Log
    // ─────────────────────────────────────────────────────────────────────────

    private void addLog(String message) {
        String ts  = new SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(new Date());
        String cur = authLogText.getText().toString();
        authLogText.setText(ts + "  " + message + (cur.isEmpty() ? "" : "\n" + cur));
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
            perms.add(Manifest.permission.BLUETOOTH_CONNECT);
            perms.add(Manifest.permission.BLUETOOTH_SCAN);
        } else {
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
        setUiMode(UiMode.PERMISSIONS_NEEDED, getString(R.string.auth_title_permissions),
                "Bluetooth access is needed to talk to the ESP32");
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
            setUiMode(UiMode.PERMISSIONS_NEEDED, getString(R.string.auth_title_permissions),
                    "Grant Bluetooth permission to continue");
            toast("Bluetooth permissions are required.");
        }
    }

    private boolean checkBluetoothAvailable() {
        if (BluetoothAdapter.getDefaultAdapter() != null) return true;
        setUiMode(UiMode.BT_UNAVAILABLE, getString(R.string.auth_title_bt_unavailable), "This device has no Bluetooth radio");
        toast("Bluetooth not supported on this device");
        return false;
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        stopPulse();
        bondExecutor.shutdownNow();
    }
}
