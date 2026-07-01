package com.vex.evbatterymonitor.data.datasource;

import android.os.Handler;
import android.os.Looper;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import com.vex.evbatterymonitor.data.model.DeviceStatus;

public class SimulatedDataSource implements DeviceDataSource {
    // Singleton instance
    private static SimulatedDataSource instance;

    private final MutableLiveData<DeviceStatus> deviceStatusLiveData;
    private final Handler handler;
    private boolean isRunning;
    private DeviceStatus currentStatus;

    // Private constructor for singleton
    private SimulatedDataSource() {
        this.deviceStatusLiveData = new MutableLiveData<>();
        this.handler = new Handler(Looper.getMainLooper());
        this.currentStatus = new DeviceStatus();
        this.isRunning = false;
    }

    // Singleton getter
    public static SimulatedDataSource getInstance() {
        if (instance == null) {
            instance = new SimulatedDataSource();
        }
        return instance;
    }

    @Override
    public void startMonitoring() {
        if (isRunning) return;
        isRunning = true;
        currentStatus = new DeviceStatus();
        deviceStatusLiveData.postValue(currentStatus);
    }

    @Override
    public void stopMonitoring() {
        isRunning = false;
        handler.removeCallbacksAndMessages(null);
    }

    @Override
    public LiveData<DeviceStatus> getDeviceStatus() {
        return deviceStatusLiveData;
    }

    @Override
    public boolean isConnected() {
        return isRunning;
    }

    @Override
    public void connect() {
        startMonitoring();
    }

    @Override
    public void disconnect() {
        stopMonitoring();
    }

    // ============================================================
    // GETTERS - For SimulationActivity
    // ============================================================

    public boolean isBatteryPresent() {
        return currentStatus != null && currentStatus.isBatteryPresent();
    }

    public boolean isCompartmentClosed() {
        return currentStatus != null && currentStatus.isCompartmentClosed();
    }

    public float getDistanceCm() {
        return currentStatus != null ? currentStatus.getDistanceCm() : 25.0f;
    }

    public String getMode() {
        return currentStatus != null ? currentStatus.getMode() : "ARMED";
    }

    public boolean isAlarmActive() {
        return currentStatus != null && currentStatus.isAlarmActive();
    }

    // ============================================================
    // SETTERS - For SimulationActivity
    // ============================================================

    public void setBatteryPresent(boolean present) {
        if (currentStatus == null) return;
        currentStatus.setBatteryPresent(present);
        if (!present) {
            currentStatus.setDistanceCm(45.0f);
        } else {
            currentStatus.setDistanceCm(25.0f);
        }
        updateStatus();
        checkAlarmConditions();
    }

    public void setCompartmentClosed(boolean closed) {
        if (currentStatus == null) return;
        currentStatus.setCompartmentClosed(closed);
        updateStatus();
        checkAlarmConditions();
    }

    public void setDistanceCm(float distance) {
        if (currentStatus == null) return;
        currentStatus.setDistanceCm(distance);
        updateStatus();
    }

    // ============================================================
    // USER CONTROLS - Called from MainActivity buttons
    // ============================================================

    public void toggleBattery() {
        if (currentStatus == null) return;
        boolean current = currentStatus.isBatteryPresent();
        setBatteryPresent(!current);
    }

    public void toggleCompartment() {
        if (currentStatus == null) return;
        boolean current = currentStatus.isCompartmentClosed();
        setCompartmentClosed(!current);
    }

    public void triggerAlarm() {
        if (currentStatus == null) return;
        currentStatus.setAlarmActive(true);
        currentStatus.setMode("ALARM");
        updateStatus();
    }

    public void enterMaintenance() {
        if (currentStatus == null) return;
        currentStatus.setAlarmActive(false);
        currentStatus.setMode("MAINTENANCE");
        updateStatus();
    }

    public void enterArmed() {
        if (currentStatus == null) return;
        currentStatus.setAlarmActive(false);
        currentStatus.setMode("ARMED");
        currentStatus.setBatteryPresent(true);
        currentStatus.setCompartmentClosed(true);
        currentStatus.setDistanceCm(25.0f);
        updateStatus();
    }

    public void resetAll() {
        if (currentStatus == null) return;
        currentStatus.setBatteryPresent(true);
        currentStatus.setCompartmentClosed(true);
        currentStatus.setAlarmActive(false);
        currentStatus.setDistanceCm(25.0f);
        currentStatus.setMode("ARMED");
        updateStatus();
    }

    // ============================================================
    // PRIVATE HELPERS
    // ============================================================

    private void updateStatus() {
        if (currentStatus == null) return;
        currentStatus.setTimestamp(System.currentTimeMillis());
        deviceStatusLiveData.postValue(currentStatus);
    }

    private void checkAlarmConditions() {
        if (currentStatus == null) return;
        // Auto-trigger alarm if compartment is open AND battery is missing
        // AND not in maintenance mode
        if (!currentStatus.isCompartmentClosed() && !currentStatus.isBatteryPresent()) {
            if (!currentStatus.isAlarmActive() && !currentStatus.getMode().equals("MAINTENANCE")) {
                currentStatus.setAlarmActive(true);
                currentStatus.setMode("ALARM");
                updateStatus();
            }
        }
    }
}