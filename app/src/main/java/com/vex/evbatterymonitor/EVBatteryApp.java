package com.vex.evbatterymonitor;

import android.app.Application;
import com.vex.evbatterymonitor.data.datasource.BluetoothDataSource;

/**
 * Application-scoped holder for the single {@link BluetoothDataSource} instance.
 *
 * The Bluetooth connection (and its authentication state) must survive the
 * hand-off between the auth screen and the dashboard screen, so it is owned
 * here rather than by any one Activity.
 */
public class EVBatteryApp extends Application {

    public static final String ESP32_MAC = "88:57:21:E0:83:22"; // ← Use MAC shown in Serial Monitor

    private BluetoothDataSource dataSource;

    @Override
    public void onCreate() {
        super.onCreate();
        dataSource = new BluetoothDataSource();
        dataSource.setContext(this);
    }

    public BluetoothDataSource getDataSource() {
        return dataSource;
    }
}
