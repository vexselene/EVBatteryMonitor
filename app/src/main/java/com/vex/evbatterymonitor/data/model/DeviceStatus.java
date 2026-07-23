package com.vex.evbatterymonitor.data.model;

import com.google.gson.annotations.SerializedName;

public class DeviceStatus {
    @SerializedName("battery")
    private boolean batteryPresent;

    @SerializedName("compartment")
    private boolean compartmentClosed;

    @SerializedName("alarm")
    private boolean alarmActive;

    @SerializedName("distance")
    private float distanceCm;

    @SerializedName("mode")
    private String mode;

    private long timestamp;

    public DeviceStatus() {
        this.batteryPresent = true;
        this.compartmentClosed = true;
        this.alarmActive = false;
        this.distanceCm = 25.0f;
        this.mode = "ARMED";
        this.timestamp = System.currentTimeMillis();
    }

    // getters and setters unchanged...
    public boolean isBatteryPresent() { return batteryPresent; }
    public boolean isCompartmentClosed() { return compartmentClosed; }
    public boolean isAlarmActive() { return alarmActive; }
    public float getDistanceCm() { return distanceCm; }
    public String getMode() { return mode; }
    public long getTimestamp() { return timestamp; }

    public void setBatteryPresent(boolean batteryPresent) { this.batteryPresent = batteryPresent; }
    public void setCompartmentClosed(boolean compartmentClosed) { this.compartmentClosed = compartmentClosed; }
    public void setAlarmActive(boolean alarmActive) { this.alarmActive = alarmActive; }
    public void setDistanceCm(float distanceCm) { this.distanceCm = distanceCm; }
    public void setMode(String mode) { this.mode = mode; }
    public void setTimestamp(long timestamp) { this.timestamp = timestamp; }

    public String getStatusText() {
        if (alarmActive) return "🔴 ALARM ACTIVE";
        if (mode.equals("MAINTENANCE")) return "🟡 MAINTENANCE MODE";
        if (!compartmentClosed) return "🟠 COMPARTMENT OPEN";
        if (!batteryPresent) return "⚠️ BATTERY MISSING";
        return "🟢 SYSTEM ARMED";
    }

    public int getStatusColor() {
        if (alarmActive) return 0xFFFF0000;
        if (mode.equals("MAINTENANCE")) return 0xFFFFC107;
        if (!compartmentClosed || !batteryPresent) return 0xFFFF9800;
        return 0xFF4CAF50;
    }
}