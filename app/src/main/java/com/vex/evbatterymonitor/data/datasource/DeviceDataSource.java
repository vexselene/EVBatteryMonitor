package com.vex.evbatterymonitor.data.datasource;

import androidx.lifecycle.LiveData;
import com.vex.evbatterymonitor.data.model.DeviceStatus;

public interface DeviceDataSource {
    void startMonitoring();
    void stopMonitoring();
    LiveData<DeviceStatus> getDeviceStatus();
    boolean isConnected();
    void connect();
    void disconnect();
}