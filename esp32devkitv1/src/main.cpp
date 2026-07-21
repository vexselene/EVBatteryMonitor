#include <Arduino.h>
#include <BluetoothSerial.h>
#include <Preferences.h>
#include "esp_spp_api.h"
#include "esp_bt_main.h"
#include "esp_system.h"

// ─── Prototypes ─────────────────────────────────────────────
void     handleAuthLine(String line);
void     handleCommand(String command);
void     sendSensorData();
void     resetPairing();
extern "C" void spp_callback(esp_spp_cb_event_t event, esp_spp_cb_param_t *param);

// ─── Hardware ───────────────────────────────────────────────
#define RESET_PIN   0
#define LED_PIN     2

// ─── Storage ────────────────────────────────────────────────
BluetoothSerial SerialBT;
Preferences     prefs;

const char* NS          = "secure";
const char* KEY_TOKEN   = "authToken";

// ─── Persistent state ──────────────────────────────────────
String  authToken  = "";
bool    isPaired   = false;

// ─── Per-connection state ─────────────────────────────────
volatile bool   sppConnectFlag    = false;
volatile bool   sppDisconnectFlag = false;

bool            sppOpened       = false;
bool            isAuthenticated = false;
int             authAttempts    = 0;
unsigned long   connectedAt     = 0;
bool            authTimedOut    = false;

const int             MAX_AUTH_ATTEMPTS = 5;
const unsigned long   AUTH_TIMEOUT_MS   = 15000;

// ─── Sensor simulation ──────────────────────────────────────
float  dist          = 25.0f;
bool   battPresent   = true;
bool   compartClosed = true;
bool   alarmActive   = false;
String mode          = "ARMED";

// ============================================================
// SETUP
// ============================================================
void setup() {
    Serial.begin(115200);
    delay(100);
    Serial.println("\n=== EV Battery Monitor ===");

    pinMode(RESET_PIN, INPUT_PULLUP);
    pinMode(LED_PIN,   OUTPUT);
    digitalWrite(LED_PIN, LOW);

    // ── Load NVS ────────────────────────────────────────────
    prefs.begin(NS, true);
    authToken = prefs.getString(KEY_TOKEN, "");
    prefs.end();

    if (authToken != "") {
        isPaired = true;
        Serial.println("Token loaded from NVS.");
    } else {
        Serial.println("No token in NVS — waiting for app to pair.");
    }

    // ── Bluetooth ────────────────────────────────────────────
    esp_spp_register_callback(spp_callback);
    delay(20);

    if (!SerialBT.begin("EVBatteryMonitor")) {
        Serial.println("ERROR: SerialBT.begin() failed");
    } else {
        Serial.println("Bluetooth ready: EVBatteryMonitor");
    }

    Serial.println("Waiting for connection...");
}

// ============================================================
// MAIN LOOP
// ============================================================
void loop() {
    // ── Process SPP callback flags ───────────────────────────
    if (sppConnectFlag) {
        sppConnectFlag = false;
        sppOpened = true;
        isAuthenticated = false;
        authAttempts = 0;
        authTimedOut = false;
        connectedAt = millis();
        Serial.println("SPP OPEN");
    }

    if (sppDisconnectFlag) {
        sppDisconnectFlag = false;
        Serial.println("SPP CLOSE");
        sppOpened = false;
        isAuthenticated = false;
        authAttempts = 0;
        authTimedOut = false;
    }

    // ── Reset button ─────────────────────────────────────────
    if (digitalRead(RESET_PIN) == LOW) {
        unsigned long held = millis();
        Serial.println("Reset button held — release within 3 s to cancel...");
        while (digitalRead(RESET_PIN) == LOW) {
            if (millis() - held > 3000) {
                resetPairing();
                while (digitalRead(RESET_PIN) == LOW) delay(10);
                return;
            }
            delay(50);
        }
        Serial.println("Reset cancelled.");
    }

    // ── No client ────────────────────────────────────────────
    if (!SerialBT.hasClient()) {
        // CRITICAL: Always clear auth state when client is gone
        if (isAuthenticated || sppOpened) {
            isAuthenticated = false;
            authAttempts = 0;
            authTimedOut = false;
            sppOpened = false;
            Serial.println("Client gone — state cleared.");
        }
        
        static unsigned long lastBlink = 0;
        if (millis() - lastBlink > 800) {
            lastBlink = millis();
            digitalWrite(LED_PIN, !digitalRead(LED_PIN));
        }
        delay(50);
        return;
    }

    // ── Client connected ─────────────────────────────────────
    digitalWrite(LED_PIN, HIGH);

    // ── Auth timeout check ───────────────────────────────────
    if (!isAuthenticated && !authTimedOut && sppOpened) {
        if (millis() - connectedAt > AUTH_TIMEOUT_MS) {
            Serial.println("Auth timeout — disconnecting.");
            authTimedOut = true;
            SerialBT.println("AUTH_LOCKOUT");
            delay(200);
            SerialBT.disconnect();
            return;
        }
    }

    // ── Read incoming line ───────────────────────────────────
    if (SerialBT.available()) {
        String line = SerialBT.readStringUntil('\n');
        line.trim();
        if (line.length() == 0) { delay(5); return; }

        Serial.println("RX: " + line);

        if (!isAuthenticated) {
            if (line.startsWith("AUTH ")) {
                handleAuthLine(line);
            } else {
                Serial.println("Ignored pre-auth non-AUTH line.");
            }
        } else {
            handleCommand(line);
        }
    }

    // ── Periodic sensor data ─────────────────────────────────
    if (isAuthenticated) {
        static unsigned long lastSend = 0;
        if (millis() - lastSend > 2000) {
            lastSend = millis();
            sendSensorData();

            dist += 0.5f;
            if (dist > 40.0f) dist = 20.0f;

            static int tick = 0;
            tick++;
            if (tick % 5 == 0) battPresent   = !battPresent;
            if (tick % 7 == 0) compartClosed  = !compartClosed;
        }
    }

    delay(10);
}

// ============================================================
// AUTH HANDLER
// ============================================================
void handleAuthLine(String line) {
    Serial.println("=== AUTH DEBUG ===");
    Serial.println("Raw RX line: [" + line + "]");

    if (line.length() <= 5) {
        Serial.println("REJECT: too short");
        SerialBT.println("AUTH_FAIL");
        return;
    }

    String received = line.substring(5);
    received.trim();
    
    Serial.println("Token: [" + received + "]");
    Serial.println("isPaired: " + String(isPaired ? "true" : "false"));
    Serial.println("Stored: [" + authToken + "]");

    // ── First pair ───────────────────────────────────────────
    if (!isPaired || authToken.equals("")) {
        Serial.println("PATH: First pair");
        authToken = received;

        prefs.begin(NS, false);
        prefs.putString(KEY_TOKEN, authToken);
        prefs.end();

        isPaired = true;

        isAuthenticated = true;
        authAttempts = 0;
        SerialBT.println("AUTH_NEW_OK");
        Serial.println("SENT: AUTH_NEW_OK");
        sendSensorData();
        return;
    }

    // ── Token check ──────────────────────────────────────────
    if (received.equals(authToken)) {
        Serial.println("PATH: Token match");
        isAuthenticated = true;
        authAttempts = 0;
        SerialBT.println("AUTH_OK");
        Serial.println("SENT: AUTH_OK");
        sendSensorData();
    } else {
        Serial.println("PATH: Token mismatch");
        authAttempts++;
        Serial.printf("Auth FAIL %d/%d\n", authAttempts, MAX_AUTH_ATTEMPTS);
        SerialBT.println("AUTH_FAIL");

        if (authAttempts >= MAX_AUTH_ATTEMPTS) {
            Serial.println("Lockout");
            SerialBT.println("AUTH_LOCKOUT");
            delay(300);
            SerialBT.disconnect();
            authAttempts = 0;
        }
    }
}

// ============================================================
// COMMAND HANDLER
// ============================================================
void handleCommand(String cmd) {
    Serial.println("CMD: " + cmd);

    if (cmd.equals("GET_STATUS")) {
        sendSensorData();
    } else if (cmd.equals("ARMED")) {
        mode = "ARMED";
        alarmActive = false;
        battPresent = true;
        compartClosed = true;
        dist = 25.0f;
        Serial.println("Mode → ARMED");
        sendSensorData();
    } else if (cmd.equals("MAINTENANCE")) {
        mode = "MAINTENANCE";
        alarmActive = false;
        Serial.println("Mode → MAINTENANCE");
        sendSensorData();
    } else if (cmd.equals("TRIGGER_ALARM")) {
        alarmActive = true;
        mode = "ALARM";
        Serial.println("ALARM triggered");
        sendSensorData();
    } else if (cmd.equals("RESET")) {
        mode = "ARMED";
        alarmActive = false;
        battPresent = true;
        compartClosed = true;
        dist = 25.0f;
        Serial.println("System reset");
        sendSensorData();
    } else {
        Serial.println("Unknown command: " + cmd);
        SerialBT.println("{\"error\":\"unknown_command\"}");
    }
}

// ============================================================
// SENSOR DATA
// ============================================================
void sendSensorData() {
    String json = "{";
    json += "\"battery\":"    + String(battPresent   ? "true" : "false") + ",";
    json += "\"compartment\":" + String(compartClosed ? "true" : "false") + ",";
    json += "\"alarm\":"      + String(alarmActive   ? "true" : "false") + ",";
    json += "\"distance\":"   + String(dist, 1)                           + ",";
    json += "\"mode\":\""     + mode + "\"";
    json += "}";

    SerialBT.println(json);
    Serial.println("TX: " + json);
}

// ============================================================
// RESET PAIRING
// ============================================================
void resetPairing() {
    Serial.println("=== PAIRING RESET ===");

    prefs.begin(NS, false);
    prefs.remove(KEY_TOKEN);
    prefs.end();

    authToken       = "";
    isPaired        = false;
    isAuthenticated = false;
    authAttempts    = 0;
    authTimedOut    = false;
    sppOpened       = false;

    for (int i = 0; i < 3; i++) {
        digitalWrite(LED_PIN, HIGH); delay(150);
        digitalWrite(LED_PIN, LOW);  delay(150);
    }

    Serial.println("Reset done. Waiting for first pair.");
}

// ============================================================
// SPP CALLBACK
// ============================================================
extern "C" void spp_callback(esp_spp_cb_event_t event, esp_spp_cb_param_t *param) {
    switch (event) {
        case ESP_SPP_SRV_OPEN_EVT:
        case ESP_SPP_OPEN_EVT:
            sppConnectFlag = true;
            break;

        case ESP_SPP_CLOSE_EVT:
            sppDisconnectFlag = true;
            break;

        default:
            break;
    }
}