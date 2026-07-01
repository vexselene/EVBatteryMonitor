package com.vex.evbatterymonitor.ui.main;

import androidx.annotation.NonNull;
import androidx.lifecycle.ViewModel;
import androidx.lifecycle.ViewModelProvider;
import com.vex.evbatterymonitor.data.repository.DeviceRepository;

public class MainViewModelFactory implements ViewModelProvider.Factory {
    private final DeviceRepository repository;

    public MainViewModelFactory(DeviceRepository repository) {
        this.repository = repository;
    }

    @NonNull
    @Override
    public <T extends ViewModel> T create(@NonNull Class<T> modelClass) {
        if (modelClass.isAssignableFrom(MainViewModel.class)) {
            return (T) new MainViewModel(repository);
        }
        throw new IllegalArgumentException("Unknown ViewModel class");
    }
}