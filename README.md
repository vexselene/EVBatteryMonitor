# EV Battery Theft Detection and Monitoring System

An IoT-based battery theft detection and monitoring system for electric vehicles.

## Overview

This project aims to improve the security of electric vehicle batteries by detecting unauthorized battery removal and compartment access. The system uses an ESP32 microcontroller, RFID authentication, Bluetooth communication, and the Blynk IoT platform to provide local and remote monitoring.

## Features

- Battery presence detection using ultrasonic sensor
- Battery compartment tamper detection using hall-effect sensor
- RFID-based maintenance authentication
- Bluetooth communication with Android application
- Remote monitoring using Blynk IoT dashboard
- Finite State Machine (FSM) based system control
- JSON-based communication protocol
- Local alarm with buzzer and LED indicators

## Technology Stack

- ESP32-WROOM-32 DevKit
- HC-SR04 Ultrasonic Sensor
- Hall-Effect Sensor (AH3144E)
- MFRC522 RFID Module
- PlatformIO / Arduino IDE
- Android Studio (Java)
- Blynk IoT Platform
- Wokwi Simulator

## System Architecture

The system is organized into three layers:

1. **Perception Layer** — Sensors (Ultrasonic, Hall-Effect, RFID) collect physical data
2. **Processing Layer** — ESP32 microcontroller runs the state machine and handles communication
3. **Application Layer** — Android app and Blynk dashboard provide monitoring and control

## Operating Modes

- **Armed Mode** — Default monitoring state with continuous sensor polling
- **Maintenance Mode** — 10-minute authorized servicing window with alarms disabled
- **Alarm Mode** — Theft detection state with local and remote alerts activated

## Repository Structure

```
.
├── android_app/          # Android Studio project (MVVM + LiveData)
│   ├── java/
│   │   ├── data/
│   │   │   ├── datasource/
│   │   │   │   ├── BluetoothDataSource.java
│   │   │   │   └── DeviceDataSource.java
│   │   │   ├── model/
│   │   │   │   └── DeviceStatus.java
│   │   │   └── repository/
│   │   │       └── DeviceRepository.java
│   │   └── ui/
│   │       ├── auth/
│   │       │   ├── AuthActivity.java
│   │       │   └── AuthViewModel.java
│   │       ├── main/
│   │       │   ├── MainActivity.java
│   │       │   ├── MainViewModel.java
│   │       │   └── MainViewModelFactory.java
│   │       └── splash/
│   │           └── SplashActivity.java
│   └── res/
│       └── layout/
│           └── activity_main.xml
├── firmware/
│   ├── app_version/      # Bluetooth-only firmware
│   │   └── main.cpp
│   └── blynk_version/    # Bluetooth + Wi-Fi + Blynk firmware
│       └── main.cpp
├── wokwi_simulation/     # Wokwi project files
│   └── diagram.json
├── blynk_dashboard/      # Template export and datastream configuration
├── docs/                 # Project report and supporting documents
│   └── report.pdf
└── README.md
```

## Validation

The project was validated using a combination of simulation and hardware testing.

- Sensor logic, state transitions, and overall system workflow were verified using Wokwi simulation.
- Bluetooth communication between the Android application and ESP32 was verified using a physical ESP32 development board.
- Blynk cloud connectivity and data updates were verified using the ESP32 over Wi-Fi.

The complete hardware prototype was not physically assembled.

## Screenshots

### Android Application

*(Add screenshots here)*

### Wokwi Simulation

*(Add circuit screenshot here)*

### Blynk Dashboard

*(Add dashboard screenshot here)*

## Getting Started

### Android Application

1. Open the `android_app/` project in Android Studio.
2. Build and install the application on your device.
3. Enable Bluetooth and pair your phone with the ESP32.
4. Launch the application and connect to the ESP32.
5. Authenticate using the secure token-based protocol.

### ESP32 Firmware

1. Open the firmware folder using PlatformIO or Arduino IDE.
2. Select `blynk_version/` for (Bluetooth + Wi-Fi + Blynk).
3. Configure Wi-Fi credentials and Blynk authentication token (if using the Blynk version).
4. Build and upload the firmware to the ESP32.

### Wokwi Simulation

1. Import the `wokwi_simulation/diagram.json` into Wokwi.
2. Upload the firmware code to the simulated ESP32.
3. Test sensor behavior and state transitions without hardware.

## Communication Protocol

### Authentication

```
App sends:    "AUTH <base64(xor_token)>\n"
ESP32 replies: "AUTH_OK"       -> Token matched
               "AUTH_NEW_OK"   -> First time, token saved
               "AUTH_FAIL"     -> Wrong token
               "AUTH_LOCKOUT"  -> Too many wrong attempts
```

### Sensor Data (JSON)

```json
{
  "battery": true,
  "compartment": true,
  "alarm": false,
  "distance": 25.0,
  "mode": "ARMED"
}
```

### Commands

- `ARMED` — Switch to armed monitoring mode
- `MAINTENANCE` — Switch to maintenance mode
- `TRIGGER_ALARM` — Manually trigger alarm
- `RESET` — Reset system state

## Bill of Materials

| Component | Details | Purpose | Cost (INR) |
|-----------|---------|---------|------------|
| ESP32-WROOM-32 | DevKit board | Main controller + Wi-Fi/Bluetooth | 400 |
| HC-SR04 | Ultrasonic sensor | Battery presence detection | 150 |
| Hall-effect sensor | AH3144E | Compartment tamper detection | 50 |
| MFRC522 | RFID module | Authorized access | 250 |
| Active Buzzer | 5V | Local alarm | 100 |
| LED + Resistor | 5mm Red + 100Ω | Visual alarm | 10 |
| Power Supply | 5V USB | System power | 50 |
| Breadboard + Wires | Standard | Prototyping | 150 |
| Enclosure | ABS box | Circuit protection | 300 |
| Miscellaneous | Solder, headers | Assembly | 200 |
| **Total** | | | **~1,660** |

## Author

**Vineet Kumar**

B.Tech Computer Science and Engineering  
(Artificial Intelligence & Machine Learning)  
GL Bajaj Institute of Technology and Management

Developed during a Summer Internship at Bennett University (2026)

## License

This repository is intended for academic and educational purposes.
