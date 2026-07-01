package com.vex.evbatterymonitor;

import android.os.Bundle;
import android.view.View;
import android.widget.TextView;
import androidx.appcompat.app.AppCompatActivity;
import androidx.lifecycle.ViewModelProvider;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.vex.evbatterymonitor.data.datasource.SimulatedDataSource;
import com.vex.evbatterymonitor.data.model.DeviceStatus;
import com.vex.evbatterymonitor.data.repository.DeviceRepository;
import com.vex.evbatterymonitor.ui.main.MainViewModel;
import com.vex.evbatterymonitor.ui.main.MainViewModelFactory;
import com.vex.evbatterymonitor.ui.simulation.SimulationActivity;
import android.content.Intent;

public class MainActivity extends AppCompatActivity {
    private MainViewModel viewModel;
    private SimulatedDataSource dataSource;

    // UI Elements
    private TextView statusText, modeText;
    private TextView batteryStatusText, compartmentStatusText;
    private TextView distanceText;
    private TextView logText;
    private View batteryLed, compartmentLed;
    private MaterialCardView statusCard;
    private MaterialButton btnMaintenance, btnArmed;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        initializeViews();
        setupViewModel();
        observeData();
        setupButtons();
    }

    private void initializeViews() {
        statusText = findViewById(R.id.statusText);
        modeText = findViewById(R.id.modeText);
        batteryStatusText = findViewById(R.id.batteryStatusText);
        compartmentStatusText = findViewById(R.id.compartmentStatusText);
        distanceText = findViewById(R.id.distanceText);
        logText = findViewById(R.id.logText);
        batteryLed = findViewById(R.id.batteryLed);
        compartmentLed = findViewById(R.id.compartmentLed);
        statusCard = findViewById(R.id.statusCard);
        btnMaintenance = findViewById(R.id.btnMaintenance);
        btnArmed = findViewById(R.id.btnArmed);
    }

    private void setupViewModel() {
        dataSource = SimulatedDataSource.getInstance();
        DeviceRepository repository = new DeviceRepository(dataSource);
        MainViewModelFactory factory = new MainViewModelFactory(repository);
        viewModel = new ViewModelProvider(this, factory).get(MainViewModel.class);
    }

    private void observeData() {
        viewModel.getDeviceStatus().observe(this, this::updateUI);
    }

    private void setupButtons() {
        btnMaintenance.setOnClickListener(v -> {
            dataSource.enterMaintenance();
            addLog("🔧 Entered Maintenance Mode");
        });

        btnArmed.setOnClickListener(v -> {
            dataSource.enterArmed();
            addLog("🟢 System Armed");
        });

        // Open simulation screen (long press on toolbar)
        findViewById(R.id.toolbar).setOnLongClickListener(v -> {
            Intent intent = new Intent(this, SimulationActivity.class);
            startActivity(intent);
            return true;
        });
    }

    private void updateUI(DeviceStatus status) {
        if (status == null) return;

        // Update status
        statusText.setText(status.getStatusText());
        statusCard.setCardBackgroundColor(status.getStatusColor());
        modeText.setText(status.getMode());

        // Update battery LED
        if (status.isBatteryPresent()) {
            batteryLed.setBackgroundResource(R.drawable.led_indicator_green);
            batteryStatusText.setText("PRESENT");
            batteryStatusText.setTextColor(0xFF4CAF50);
        } else {
            batteryLed.setBackgroundResource(R.drawable.led_indicator_red);
            batteryStatusText.setText("MISSING");
            batteryStatusText.setTextColor(0xFFF44336);
        }

        // Update compartment LED
        if (status.isCompartmentClosed()) {
            compartmentLed.setBackgroundResource(R.drawable.led_indicator_green);
            compartmentStatusText.setText("CLOSED");
            compartmentStatusText.setTextColor(0xFF4CAF50);
        } else {
            compartmentLed.setBackgroundResource(R.drawable.led_indicator_red);
            compartmentStatusText.setText("OPEN");
            compartmentStatusText.setTextColor(0xFFF44336);
        }

        // Update distance
        distanceText.setText(String.format("%.1f cm", status.getDistanceCm()));

        // Update button states
        btnMaintenance.setEnabled(!status.getMode().equals("MAINTENANCE"));
        btnArmed.setEnabled(!status.getMode().equals("ARMED"));
    }

    private void addLog(String message) {
        String currentLog = logText.getText().toString();
        String timestamp = new java.text.SimpleDateFormat("HH:mm:ss",
                java.util.Locale.getDefault()).format(new java.util.Date());
        String newLog = timestamp + " | " + message + "\n" + currentLog;
        logText.setText(newLog);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (viewModel != null) viewModel.stopMonitoring();
    }
}