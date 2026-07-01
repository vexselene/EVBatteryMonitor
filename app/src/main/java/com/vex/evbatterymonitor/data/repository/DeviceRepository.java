package com.vex.evbatterymonitor.data.repository;

import androidx.lifecycle.LiveData;
import com.vex.evbatterymonitor.data.datasource.DeviceDataSource;
import com.vex.evbatterymonitor.data.model.DeviceStatus;

public class DeviceRepository {
    private final DeviceDataSource dataSource;

    public DeviceRepository(DeviceDataSource dataSource) {
        this.dataSource = dataSource;
    }

    public LiveData<DeviceStatus> getDeviceStatus() {
        return dataSource.getDeviceStatus();
    }

    public void startMonitoring() {
        dataSource.connect();
        dataSource.startMonitoring();
    }

    public void stopMonitoring() {
        dataSource.stopMonitoring();
        dataSource.disconnect();
    }

    public boolean isConnected() {
        return dataSource.isConnected();
    }
}