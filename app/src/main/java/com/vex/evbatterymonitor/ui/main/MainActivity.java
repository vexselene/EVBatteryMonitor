package com.vex.evbatterymonitor.ui.main;

import android.animation.AnimatorSet;
import android.animation.ObjectAnimator;
import android.content.Intent;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.lifecycle.ViewModelProvider;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.vex.evbatterymonitor.EVBatteryApp;
import com.vex.evbatterymonitor.R;
import com.vex.evbatterymonitor.data.datasource.BluetoothDataSource;
import com.vex.evbatterymonitor.data.model.DeviceStatus;
import com.vex.evbatterymonitor.data.repository.DeviceRepository;
import com.vex.evbatterymonitor.ui.auth.AuthActivity;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

public class MainActivity extends AppCompatActivity {

    private MainViewModel       viewModel;
    private BluetoothDataSource dataSource;

    private View              toolbarRow;
    private TextView          connectionStatusText;
    private ImageButton       btnDisconnect;
    private View              statusIconBadge;
    private ImageView         statusIcon;
    private TextView          statusText;
    private TextView          modeText;
    private View              batteryLed;
    private TextView          batteryStatusText;
    private View              compartmentLed;
    private TextView          compartmentStatusText;
    private TextView          distanceText;
    private ProgressBar       distanceBar;
    private MaterialButton    btnMaintenance;
    private MaterialButton    btnArmed;
    private TextView          btnClearLog;
    private TextView          logText;
    private ScrollView        logScroll;
    private View              mainBottomSpacer;
    private MaterialCardView  overviewCard;
    private MaterialCardView  indicatorRowLeft;
    private MaterialCardView  indicatorRowRight;
    private MaterialCardView  distanceCard;
    private MaterialCardView  logCard;
    private View              actionButtonsRow;

    private boolean disconnectedByUser = false;
    private boolean firstUpdate        = true;
    private int     lastProgress       = 0;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        setContentView(R.layout.activity_main);

        dataSource = ((EVBatteryApp) getApplication()).getDataSource();

        bindViews();
        applyInsets();
        setupButtons();
        setupViewModel();
        observeConnection();
        observeSensorData();

        setConnectedBadge(dataSource.isConnected());
        addLog("Dashboard loaded — authenticated session active");
        playEntranceAnimation();
    }

    private void bindViews() {
        toolbarRow           = findViewById(R.id.toolbarRow);
        connectionStatusText = findViewById(R.id.connectionStatusText);
        btnDisconnect        = findViewById(R.id.btnDisconnect);
        statusIconBadge      = findViewById(R.id.statusIconBadge);
        statusIcon           = findViewById(R.id.statusIcon);
        statusText           = findViewById(R.id.statusText);
        modeText             = findViewById(R.id.modeText);
        batteryLed           = findViewById(R.id.batteryLed);
        batteryStatusText    = findViewById(R.id.batteryStatusText);
        compartmentLed       = findViewById(R.id.compartmentLed);
        compartmentStatusText= findViewById(R.id.compartmentStatusText);
        distanceText         = findViewById(R.id.distanceText);
        distanceBar          = findViewById(R.id.distanceBar);
        btnMaintenance       = findViewById(R.id.btnMaintenance);
        btnArmed             = findViewById(R.id.btnArmed);
        btnClearLog          = findViewById(R.id.btnClearLog);
        logText              = findViewById(R.id.logText);
        logScroll            = findViewById(R.id.logScroll);
        mainBottomSpacer     = findViewById(R.id.mainBottomSpacer);
        overviewCard         = findViewById(R.id.statusCard);
        distanceCard         = findViewById(R.id.distanceCard);
        logCard              = findViewById(R.id.logCard);
        actionButtonsRow     = findViewById(R.id.actionButtonsRow);
    }

    private void applyInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(toolbarRow, (v, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars()
                    | WindowInsetsCompat.Type.displayCutout());
            v.setPadding(v.getPaddingLeft(), Math.max(bars.top, v.getPaddingTop()),
                    v.getPaddingRight(), v.getPaddingBottom());
            return insets;
        });
        ViewCompat.setOnApplyWindowInsetsListener(mainBottomSpacer, (v, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            v.getLayoutParams().height = Math.max(bars.bottom, 4);
            v.requestLayout();
            return insets;
        });
    }

    private void setupViewModel() {
        DeviceRepository     repo    = new DeviceRepository(dataSource);
        MainViewModelFactory factory = new MainViewModelFactory(repo);
        viewModel = new ViewModelProvider(this, factory).get(MainViewModel.class);
    }

    private void playEntranceAnimation() {
        View[] targets = { overviewCard, findViewById(R.id.indicatorRow),
                           distanceCard, logCard, actionButtonsRow };
        long delay = 0;
        for (View v : targets) {
            if (v == null) continue;
            v.setAlpha(0f);
            v.setTranslationY(24f);
            AnimatorSet set = new AnimatorSet();
            set.playTogether(
                    ObjectAnimator.ofFloat(v, View.ALPHA, 0f, 1f),
                    ObjectAnimator.ofFloat(v, View.TRANSLATION_Y, 24f, 0f));
            set.setDuration(320);
            set.setStartDelay(delay);
            set.setInterpolator(new DecelerateInterpolator());
            set.start();
            delay += 70;
        }
    }

    private void observeConnection() {
        dataSource.getConnectionStatus().observe(this, connected -> {
            if (connected == null) return;
            setConnectedBadge(connected);
            if (!connected && !disconnectedByUser) {
                addLog("Connection lost — returning to pairing screen");
                returnToAuth(true);
            }
        });
    }

    private void observeSensorData() {
        viewModel.getDeviceStatus().observe(this, this::updateSensorUI);
    }

    private void setConnectedBadge(boolean connected) {
        connectionStatusText.setText(connected ? "● Connected" : "● Disconnected");
        connectionStatusText.setTextColor(connected
                ? getColorRes(R.color.status_green_bright)
                : getColorRes(R.color.status_red_bright));
    }

    private int getColorRes(int resId) {
        return ContextCompat.getColor(this, resId);
    }

    private void updateSensorUI(DeviceStatus status) {
        if (status == null) return;

        String headline; int iconRes; int softColor; int brightColor;

        if (status.isAlarmActive()) {
            headline = "Alarm Active";   iconRes = R.drawable.ic_close;
            softColor = getColorRes(R.color.status_red_soft);
            brightColor = getColorRes(R.color.status_red_bright);
        } else if ("MAINTENANCE".equals(status.getMode())) {
            headline = "Maintenance Mode"; iconRes = R.drawable.ic_tool;
            softColor = getColorRes(R.color.status_amber_soft);
            brightColor = getColorRes(R.color.status_amber_bright);
        } else if (!status.isCompartmentClosed()) {
            headline = "Compartment Open"; iconRes = R.drawable.ic_close;
            softColor = getColorRes(R.color.status_amber_soft);
            brightColor = getColorRes(R.color.status_amber_bright);
        } else if (!status.isBatteryPresent()) {
            headline = "Battery Missing"; iconRes = R.drawable.ic_close;
            softColor = getColorRes(R.color.status_amber_soft);
            brightColor = getColorRes(R.color.status_amber_bright);
        } else {
            headline = "System Armed";    iconRes = R.drawable.ic_shield_check;
            softColor = getColorRes(R.color.status_green_soft);
            brightColor = getColorRes(R.color.status_green_bright);
        }

        statusText.setText(headline);
        statusIcon.setImageResource(iconRes);
        statusIcon.setColorFilter(brightColor);
        ((GradientDrawable) statusIconBadge.getBackground().mutate()).setColor(softColor);

        switch (status.getMode()) {
            case "ARMED":
                modeText.setText("Armed");
                modeText.setBackgroundResource(R.drawable.bg_pill_green_dark);
                modeText.setTextColor(getColorRes(R.color.status_green_bright)); break;
            case "MAINTENANCE":
                modeText.setText("Maintenance");
                modeText.setBackgroundResource(R.drawable.bg_pill_amber_dark);
                modeText.setTextColor(getColorRes(R.color.status_amber_bright)); break;
            case "ALARM":
                modeText.setText("Alarm");
                modeText.setBackgroundResource(R.drawable.bg_pill_red_dark);
                modeText.setTextColor(getColorRes(R.color.status_red_bright)); break;
            default:
                modeText.setText(status.getMode());
                modeText.setBackgroundResource(R.drawable.bg_pill_teal_dark);
                modeText.setTextColor(getColorRes(R.color.status_teal_bright));
        }

        if (status.isBatteryPresent()) {
            batteryLed.setBackgroundResource(R.drawable.shape_dot_green);
            batteryStatusText.setText("Present");
            batteryStatusText.setTextColor(getColorRes(R.color.text_primary_dark));
        } else {
            batteryLed.setBackgroundResource(R.drawable.shape_dot_red);
            batteryStatusText.setText("Missing");
            batteryStatusText.setTextColor(getColorRes(R.color.status_red_bright));
        }

        if (status.isCompartmentClosed()) {
            compartmentLed.setBackgroundResource(R.drawable.shape_dot_green);
            compartmentStatusText.setText("Closed");
            compartmentStatusText.setTextColor(getColorRes(R.color.text_primary_dark));
        } else {
            compartmentLed.setBackgroundResource(R.drawable.shape_dot_red);
            compartmentStatusText.setText("Open");
            compartmentStatusText.setTextColor(getColorRes(R.color.status_red_bright));
        }

        float dist = status.getDistanceCm();
        distanceText.setText(String.format(Locale.getDefault(), "%.1f cm", dist));
        int newProgress = Math.max(0, Math.min((int)(dist * 2f), 100));
        if (firstUpdate) {
            distanceBar.setProgress(newProgress);
            firstUpdate = false;
        } else if (newProgress != lastProgress) {
            ObjectAnimator a = ObjectAnimator.ofInt(distanceBar, "progress", lastProgress, newProgress);
            a.setDuration(350);
            a.setInterpolator(new DecelerateInterpolator());
            a.start();
        }
        lastProgress = newProgress;
    }

    private void setupButtons() {
        btnMaintenance.setOnClickListener(v -> sendCommand("MAINTENANCE", "Maintenance mode requested"));
        btnArmed.setOnClickListener(v -> sendCommand("ARMED", "Armed mode requested"));
        btnClearLog.setOnClickListener(v -> { logText.setText(""); addLog("Log cleared"); });
        btnDisconnect.setOnClickListener(v -> disconnectManually());
    }

    private void sendCommand(String cmd, String log) {
        if (!dataSource.isConnected()) { toast("Not connected"); addLog("Cannot send — not connected"); return; }
        dataSource.sendCommand(cmd);
        addLog(log);
    }

    private void disconnectManually() {
        disconnectedByUser = true;
        dataSource.disconnect();
        toast("Disconnected from ESP32");
        returnToAuth(false);
    }

    private void returnToAuth(boolean autoReconnect) {
        Intent i = new Intent(this, AuthActivity.class);
        i.putExtra(AuthActivity.EXTRA_AUTO_CONNECT, autoReconnect);
        startActivity(i);
        overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out);
        finish();
    }

    private void addLog(String message) {
        String ts = new SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(new Date());
        String cur = logText.getText().toString();
        logText.setText(ts + "  " + message + (cur.isEmpty() ? "" : "\n" + cur));
    }

    private void toast(String msg) { Toast.makeText(this, msg, Toast.LENGTH_SHORT).show(); }
}
