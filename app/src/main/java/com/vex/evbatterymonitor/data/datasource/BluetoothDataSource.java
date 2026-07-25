package com.vex.evbatterymonitor.data.datasource;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothSocket;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.util.Log;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import com.vex.evbatterymonitor.data.model.DeviceStatus;
import com.google.gson.Gson;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Auth flow (app-initiated — app speaks first):
 *
 *   [App connects via RFCOMM]
 *        │
 *        ▼
 *   App sends "AUTH <token>\n"  immediately after socket opens.
 *   Token is loaded from SharedPreferences (or generated fresh on first pair).
 *        │
 *        ▼
 *   ESP32 replies:
 *     "AUTH_OK"      → known device, token matched → stream JSON sensor data
 *     "AUTH_NEW_OK"  → first pair, ESP32 saved token to NVS → stream JSON sensor data
 *     "AUTH_FAIL"    → token mismatch → disconnect, clear saved token, notify UI
 *     "AUTH_LOCKOUT" → too many bad attempts → disconnect, notify UI
 */
public class BluetoothDataSource implements DeviceDataSource {

    private static final String TAG        = "BT_DataSource";
    private static final UUID   SPP_UUID   = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB");
    private static final String PREFS_NAME = "EVBatteryPrefs";
    private static final String KEY_TOKEN  = "auth_token";

    // Must match XOR_KEY in the ESP32 firmware (main.cpp) exactly — this is
    // wire-level obfuscation of the auth token, not real encryption.
    private static final byte[] XOR_KEY = {
            (byte) 0x42, (byte) 0x13, (byte) 0xA7, (byte) 0x9F,
            (byte) 0xE2, (byte) 0x88, (byte) 0x31, (byte) 0x5C,
            (byte) 0x77, (byte) 0xDD, (byte) 0x04, (byte) 0xB6,
            (byte) 0x1A, (byte) 0x3E, (byte) 0xF0, (byte) 0x69
    };

    private final MutableLiveData<DeviceStatus> deviceStatusLiveData    = new MutableLiveData<>();
    private final MutableLiveData<Boolean>      connectionStatusLiveData = new MutableLiveData<>();
    private final MutableLiveData<String>       authStatusLiveData       = new MutableLiveData<>();

    private final ExecutorService executor    = Executors.newSingleThreadExecutor();
    // Dedicated to the timed auth-response read only. It must NOT be the same
    // pool as `executor`: connectToDevice() runs on `executor` and then blocks
    // waiting on this read, so submitting the read to `executor` itself would
    // deadlock (the single worker thread is busy blocking on its own future).
    private final ExecutorService readExecutor = Executors.newSingleThreadExecutor();
    private final Handler         mainHandler = new Handler(Looper.getMainLooper());
    private final Gson            gson        = new Gson();

    private BluetoothSocket socket;
    private BufferedReader  reader;
    private OutputStream    outputStream;

    private volatile boolean isRunning    = false;
    private volatile boolean isConnected  = false;
    private volatile boolean isAuthorized = false;

    private Context appContext;
    private String  savedToken;

    // ─────────────────────────────────────────────────────────────────────────
    // Public API
    // ─────────────────────────────────────────────────────────────────────────

    public void setContext(Context context) {
        appContext = context.getApplicationContext();
        savedToken = loadToken();
        Log.d(TAG, savedToken != null ? "Token loaded from prefs" : "No token — first pair");
    }

    public LiveData<DeviceStatus> getDeviceStatus()      { return deviceStatusLiveData; }
    public LiveData<Boolean>      getConnectionStatus()  { return connectionStatusLiveData; }
    public LiveData<String>       getAuthStatus()        { return authStatusLiveData; }
    public boolean                isConnected()          { return isConnected; }
    public boolean                isAuthorized()         { return isAuthorized; }

    /** Entry point. Runs connect → auth → monitor as one unbroken executor task. */
    public void connectToDevice(String address) {
        if (isRunning) { Log.w(TAG, "Already running"); return; }
        postAuthStatus("CONNECTING");

        executor.execute(() -> {
            if (!openSocket(address)) { postAuthStatus("CONNECT_FAILED"); return; }
            if (!runAuth())            { closeSocket(); return; }
            runMonitorLoop();
        });
    }

    /** Send a command (e.g. "ARMED", "MAINTENANCE"). Only works after auth. */
    public void sendCommand(String command) {
        if (!isAuthorized) { postAuthStatus("NOT_AUTHORIZED"); return; }
        if (!isConnected)  { postStatus(false, "Not connected"); return; }
        executor.execute(() -> {
            try { writeLine(command); }
            catch (IOException e) { Log.e(TAG, "sendCommand failed: " + e.getMessage()); }
        });
    }

    public void disconnect() {
        isRunning = isConnected = isAuthorized = false;
        closeSocket();
        postStatus(false, "Disconnected");
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Step 1 — Open socket
    // ─────────────────────────────────────────────────────────────────────────

    @SuppressWarnings("MissingPermission")
    private boolean openSocket(String address) {
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        if (adapter == null) { postStatus(false, "BT not available"); return false; }
        if (!adapter.isEnabled()) { postStatus(false, "BT disabled"); return false; }

        BluetoothDevice device;
        try { device = adapter.getRemoteDevice(address); }
        catch (IllegalArgumentException e) { postStatus(false, "Bad MAC: " + address); return false; }

        try { adapter.cancelDiscovery(); } catch (Exception ignored) {}

        BluetoothSocket s = null;
        int attempts = 0;
        final int MAX_ATTEMPTS = 3;

        while (s == null && attempts < MAX_ATTEMPTS) {
            attempts++;
            Log.d(TAG, "Socket attempt " + attempts + "/" + MAX_ATTEMPTS);

            s = trySocket(() -> device.createInsecureRfcommSocketToServiceRecord(SPP_UUID), "insecure-SPP");

            if (s == null) {
                s = trySocket(() -> {
                    Method m = device.getClass().getMethod("createRfcommSocket", int.class);
                    return (BluetoothSocket) m.invoke(device, 1);
                }, "reflect-ch1");
            }

            if (s == null) {
                Log.w(TAG, "All socket creation methods failed on attempt " + attempts);
                try { Thread.sleep(500); } catch (InterruptedException ignored) {}
                continue;
            }

            socket = s;
            try {
                Thread.sleep(300);
                socket.connect();
                reader       = new BufferedReader(new InputStreamReader(socket.getInputStream()));
                outputStream = socket.getOutputStream();
                isConnected  = true;
                postStatus(true, "Connected");
                return true;

            } catch (IOException e) {
                Log.e(TAG, "connect() failed on attempt " + attempts + ": " + e.getMessage());
                closeSocket();
                s = null;
                if (attempts < MAX_ATTEMPTS) {
                    try { Thread.sleep(1000); } catch (InterruptedException ignored) {}
                }
            } catch (InterruptedException e) {
                Log.e(TAG, "Sleep interrupted");
                closeSocket();
                postStatus(false, "Connection interrupted");
                return false;
            }
        }

        postStatus(false, "All connection attempts failed");
        return false;
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Step 2 — Auth (app speaks first) with timeout
    // ─────────────────────────────────────────────────────────────────────────

    private boolean runAuth() {
        postAuthStatus("AUTHENTICATING");
        try {
            boolean firstPair   = (savedToken == null);
            String  tokenToSend = firstPair
                    ? UUID.randomUUID().toString().replace("-", "")
                    : savedToken;

            Log.d(TAG, firstPair ? "First pair — sending generated token" : "Sending stored token");

            writeLine("AUTH " + xorBase64Encode(tokenToSend));

            // Read auth response with 5-second timeout using Future
            String response = readLineWithTimeout(5, TimeUnit.SECONDS);

            if (response == null) {
                Log.e(TAG, "No response from ESP32 (timeout)");
                postAuthStatus("AUTH_FAILED");
                return false;
            }

            Log.d(TAG, "ESP32 auth response: " + response.trim());

            switch (response.trim()) {
                case "AUTH_OK":
                    isAuthorized = true;
                    postAuthStatus("AUTH_SUCCESS");
                    return true;

                case "AUTH_NEW_OK":
                    persistToken(tokenToSend);
                    isAuthorized = true;
                    postAuthStatus("AUTH_PAIRED");
                    return true;

                case "AUTH_FAIL":
                    if (!firstPair) clearSavedToken();
                    postAuthStatus("AUTH_FAILED");
                    return false;

                case "AUTH_LOCKOUT":
                    postAuthStatus("AUTH_LOCKOUT");
                    return false;

                default:
                    Log.e(TAG, "Unknown ESP32 response: " + response);
                    postAuthStatus("AUTH_FAILED");
                    return false;
            }
        } catch (IOException e) {
            Log.e(TAG, "Auth error: " + e.getMessage());
            postAuthStatus("AUTH_FAILED");
            return false;
        }
    }

    /**
     * Read a line from the Bluetooth socket with a timeout.
     * Uses a separate thread to avoid blocking forever.
     */
    private String readLineWithTimeout(long timeout, TimeUnit unit) throws IOException {
        Future<String> future = readExecutor.submit(new Callable<String>() {
            @Override
            public String call() throws Exception {
                if (reader == null) return null;
                return reader.readLine();
            }
        });

        try {
            return future.get(timeout, unit);
        } catch (TimeoutException e) {
            Log.w(TAG, "Read timeout after " + timeout + " " + unit);
            future.cancel(true); // interrupt the blocking read
            return null;
        } catch (Exception e) {
            Log.e(TAG, "Read error: " + e.getMessage());
            return null;
        }
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Step 3 — Monitor loop
    // ─────────────────────────────────────────────────────────────────────────

    private void runMonitorLoop() {
        isRunning = true;
        Log.d(TAG, "Monitor loop started");
        while (isRunning && isConnected && isAuthorized) {
            try {
                String line = reader.readLine();
                if (line == null) { Log.w(TAG, "Stream closed by ESP32"); break; }
                if (!line.isEmpty()) {
                    DeviceStatus status = gson.fromJson(line, DeviceStatus.class);
                    mainHandler.post(() -> deviceStatusLiveData.setValue(status));
                }
            } catch (IOException e) {
                if (isRunning) {
                    Log.e(TAG, "Read error: " + e.getMessage());
                    isConnected = false;
                    postStatus(false, "Connection lost");
                }
                break;
            }
        }
        isRunning = false;
        Log.d(TAG, "Monitor loop ended");
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Helpers
    // ─────────────────────────────────────────────────────────────────────────

    @FunctionalInterface interface SocketFactory { BluetoothSocket create() throws Exception; }

    private BluetoothSocket trySocket(SocketFactory f, String label) {
        try { BluetoothSocket s = f.create(); Log.d(TAG, "Socket via " + label); return s; }
        catch (Exception e) { Log.d(TAG, label + " failed: " + e.getMessage()); return null; }
    }

    /**
     * Obfuscate the plain token before it goes over the wire, mirroring the ESP32
     * firmware's xorBase64Decode(): XOR each byte against the shared key cyclically,
     * then Base64-encode the result. Not real encryption — just matches the device's
     * expected wire format so the two sides can actually understand each other.
     */
    private String xorBase64Encode(String plain) {
        byte[] bytes = plain.getBytes(StandardCharsets.US_ASCII);
        byte[] xored = new byte[bytes.length];
        for (int i = 0; i < bytes.length; i++) {
            xored[i] = (byte) (bytes[i] ^ XOR_KEY[i % XOR_KEY.length]);
        }
        return Base64.encodeToString(xored, Base64.NO_WRAP);
    }

    private void writeLine(String line) throws IOException {
        if (outputStream == null) throw new IOException("outputStream null");
        outputStream.write((line + "\n").getBytes());
        outputStream.flush();
        Log.d(TAG, "Sent: " + line);
    }

    private void closeSocket() {
        try { if (socket != null) socket.close(); } catch (IOException ignored) {}
        socket = null;
        reader = null;
        outputStream = null;
        isConnected = false;
    }

    private String loadToken() {
        if (appContext == null) return null;
        return appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_TOKEN, null);
    }

    private void persistToken(String token) {
        savedToken = token;
        if (appContext == null) return;
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit().putString(KEY_TOKEN, token).apply();
        Log.d(TAG, "Token persisted to prefs");
    }

    private void clearSavedToken() {
        savedToken = null;
        if (appContext == null) return;
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit().remove(KEY_TOKEN).apply();
        Log.w(TAG, "Saved token cleared — re-pair on next connect");
    }

    private void postStatus(boolean connected, String msg) {
        Log.d(TAG, "Status: " + connected + " / " + msg);
        mainHandler.post(() -> connectionStatusLiveData.setValue(connected));
    }

    private void postAuthStatus(String s) {
        Log.d(TAG, "AuthStatus → " + s);
        mainHandler.post(() -> authStatusLiveData.setValue(s));
    }

    // DeviceDataSource interface
    @Override public void connect()         {}
    @Override public void startMonitoring() {}
    @Override public void stopMonitoring()  { isRunning = false; }
}