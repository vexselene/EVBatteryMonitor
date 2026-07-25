package com.vex.evbatterymonitor.data.model;

import com.google.gson.annotations.SerializedName;

public class DeviceStatus {
    // The ESP32 firmware sends {"battery":.., "compartment":.., "alarm":.., "distance":.., "mode":..}
    // — these annotations map the wire keys to the Java field names below. Without them Gson
    // silently leaves unmatched fields at their default-constructor values, which is why the
    // dashboard looked frozen: it kept re-rendering the same defaults on every update.
    @SerializedName("battery")     private boolean batteryPresent;
    @SerializedName("compartment") private boolean compartmentClosed;
    @SerializedName("alarm")       private boolean alarmActive;
    @SerializedName("distance")    private float   distanceCm;
    private String mode;
    private long   timestamp;

    public DeviceStatus() {
        this.batteryPresent = true;
        this.compartmentClosed = true;
        this.alarmActive = false;
        this.distanceCm = 25.0f;
        this.mode = "ARMED";
        this.timestamp = System.currentTimeMillis();
    }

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