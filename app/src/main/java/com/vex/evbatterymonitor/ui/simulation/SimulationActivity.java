package com.vex.evbatterymonitor.ui.simulation;

import android.os.Bundle;
import android.widget.SeekBar;
import android.widget.TextView;
import androidx.appcompat.app.AppCompatActivity;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.vex.evbatterymonitor.R;
import com.vex.evbatterymonitor.data.datasource.SimulatedDataSource;

public class SimulationActivity extends AppCompatActivity {
    private SimulatedDataSource dataSource;

    private MaterialSwitch toggleBattery;
    private MaterialSwitch toggleCompartment;
    private SeekBar distanceSlider;
    private TextView distanceValue;
    private MaterialButton btnMaintenance, btnArmed, btnAlarm, btnReset;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_simulation);

        // Get the shared data source from MainActivity
        dataSource = SimulatedDataSource.getInstance();

        initializeViews();
        setupControls();

        // Set initial values
        updateFromDataSource();
    }

    private void initializeViews() {
        toggleBattery = findViewById(R.id.toggleBattery);
        toggleCompartment = findViewById(R.id.toggleCompartment);
        distanceSlider = findViewById(R.id.distanceSlider);
        distanceValue = findViewById(R.id.distanceValue);
        btnMaintenance = findViewById(R.id.btnSimMaintenance);
        btnArmed = findViewById(R.id.btnSimArmed);
        btnAlarm = findViewById(R.id.btnSimAlarm);
        btnReset = findViewById(R.id.btnSimReset);
    }

    private void setupControls() {
        // Battery toggle
        toggleBattery.setOnCheckedChangeListener((buttonView, isChecked) -> {
            dataSource.setBatteryPresent(isChecked);
            updateFromDataSource();
        });

        // Compartment toggle
        toggleCompartment.setOnCheckedChangeListener((buttonView, isChecked) -> {
            dataSource.setCompartmentClosed(!isChecked);
            updateFromDataSource();
        });

        // Distance slider
        distanceSlider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (fromUser) {
                    float distance = progress / 10.0f; // 0.0 to 10.0 cm
                    dataSource.setDistanceCm(distance);
                    distanceValue.setText(String.format("%.1f cm", distance));
                }
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });

        // Mode buttons
        btnMaintenance.setOnClickListener(v -> {
            dataSource.enterMaintenance();
            updateFromDataSource();
        });

        btnArmed.setOnClickListener(v -> {
            dataSource.enterArmed();
            updateFromDataSource();
        });

        btnAlarm.setOnClickListener(v -> {
            dataSource.triggerAlarm();
            updateFromDataSource();
        });

        btnReset.setOnClickListener(v -> {
            dataSource.resetAll();
            updateFromDataSource();
        });

        // Back button in toolbar
        findViewById(R.id.toolbar).setOnClickListener(v -> finish());
    }

    private void updateFromDataSource() {
        if (dataSource == null) return;

        // Update toggle switches
        toggleBattery.setChecked(dataSource.isBatteryPresent());
        toggleCompartment.setChecked(!dataSource.isCompartmentClosed());

        // Update distance
        float dist = dataSource.getDistanceCm();
        distanceSlider.setProgress((int)(dist * 10));
        distanceValue.setText(String.format("%.1f cm", dist));
    }
}