package com.vex.evbatterymonitor.ui.main;

import androidx.lifecycle.LiveData;
import androidx.lifecycle.ViewModel;
import com.vex.evbatterymonitor.data.model.DeviceStatus;
import com.vex.evbatterymonitor.data.repository.DeviceRepository;

public class MainViewModel extends ViewModel {
    private final DeviceRepository repository;

    public MainViewModel(DeviceRepository repository) {
        this.repository = repository;
        this.repository.startMonitoring();
    }

    public LiveData<DeviceStatus> getDeviceStatus() {
        return repository.getDeviceStatus();
    }

    public void stopMonitoring() {
        repository.stopMonitoring();
    }

    @Override
    protected void onCleared() {
        super.onCleared();
        repository.stopMonitoring();
    }
}