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
const char* KEY_MAC     = "pairedMAC";
const char* KEY_TOKEN   = "authToken";

// ─── Persistent state (loaded from NVS on boot) ──────────────
String  pairedMAC  = "";
String  authToken  = "";
bool    isPaired   = false;

// ─── Per-connection state (reset on every disconnect) ─────────
volatile bool   sppConnectFlag    = false;
volatile bool   sppDisconnectFlag = false;
char            pendingMAC[18]    = {0};

String          clientMAC       = "";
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
    pairedMAC = prefs.getString(KEY_MAC,   "");
    authToken  = prefs.getString(KEY_TOKEN, "");
    prefs.end();

    if (pairedMAC != "") {
        isPaired = true;
        Serial.println("Paired MAC loaded: " + pairedMAC);
    } else {
        Serial.println("No paired MAC — first connection will pair.");
    }

    if (authToken != "") {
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

    // Print own BT MAC in same format as Android
    uint8_t mac[6];
    esp_read_mac(mac, ESP_MAC_BT);
    Serial.printf("BT MAC: %02X:%02X:%02X:%02X:%02X:%02X\n",
                  mac[0], mac[1], mac[2], mac[3], mac[4], mac[5]);

    Serial.println("Waiting for connection...");
}

// ============================================================
// MAIN LOOP
// ============================================================
void loop() {

    // ── Process SPP callback flags in safe context ───────────
    if (sppConnectFlag) {
        sppConnectFlag = false;
        clientMAC = String(pendingMAC);
        sppOpened = true;
        isAuthenticated = false;
        authAttempts = 0;
        authTimedOut = false;
        connectedAt = millis();
        Serial.println("SPP OPEN: " + clientMAC);
    }

    if (sppDisconnectFlag) {
        sppDisconnectFlag = false;
        Serial.println("SPP CLOSE: " + clientMAC);
        clientMAC = "";
        sppOpened = false;
        isAuthenticated = false;
        authAttempts = 0;
        authTimedOut = false;
    }

    // ── Reset button (hold 3 s) ──────────────────────────────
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

    // ── Periodic sensor data (authenticated only) ────────────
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
// AUTH HANDLER - debug
// ============================================================
void handleAuthLine(String line) {

    // Ensure MAC is captured if callback just fired
    if (sppConnectFlag) {
        sppConnectFlag = false;
        clientMAC = String(pendingMAC);
        sppOpened = true;
        isAuthenticated = false;
        authAttempts = 0;
        authTimedOut = false;
        connectedAt = millis();
        Serial.println("SPP OPEN (from auth): " + clientMAC);
    }

    Serial.println("=== AUTH DEBUG ===");
    Serial.println("Raw RX line: [" + line + "]");
    Serial.println("RX line length: " + String(line.length()));

    if (line.length() <= 5) {
        Serial.println("REJECT: line too short (<=5)");
        SerialBT.println("AUTH_FAIL");
        return;
    }

    String received = line.substring(5);   // strip "AUTH "
    received.trim();
    
    Serial.println("After strip+trim: [" + received + "]");
    Serial.println("Received length: " + String(received.length()));
    Serial.println("isPaired: " + String(isPaired ? "true" : "false"));
    Serial.println("authToken empty: " + String(authToken.equals("") ? "true" : "false"));
    Serial.println("Stored authToken: [" + authToken + "]");
    Serial.println("clientMAC: [" + clientMAC + "]");
    Serial.println("pairedMAC: [" + pairedMAC + "]");

    // ── First pair: NVS is empty ─────────────────────────────
    if (!isPaired || authToken.equals("")) {
        Serial.println("PATH: First pair");
        authToken = received;

        prefs.begin(NS, false);
        prefs.putString(KEY_TOKEN, authToken);
        prefs.putString(KEY_MAC,   clientMAC);
        prefs.end();

        pairedMAC = clientMAC;
        isPaired  = true;

        Serial.println("Saved token: [" + authToken + "]");
        Serial.println("Saved MAC: [" + pairedMAC + "]");

        isAuthenticated = true;
        authAttempts    = 0;
        SerialBT.println("AUTH_NEW_OK");
        Serial.println("SENT: AUTH_NEW_OK");
        sendSensorData();
        return;
    }

    // ── MAC check ────────────────────────────────────────────
    if (isPaired && !clientMAC.equals("") && !clientMAC.equals(pairedMAC)) {
        Serial.println("REJECT: MAC mismatch");
        Serial.println("clientMAC=[" + clientMAC + "] pairedMAC=[" + pairedMAC + "]");
        SerialBT.println("AUTH_FAIL");
        delay(300);
        SerialBT.disconnect();
        return;
    }

    // ── Token check ──────────────────────────────────────────
    Serial.println("Comparing: received=[" + received + "] vs stored=[" + authToken + "]");
    
    if (received.equals(authToken)) {
        Serial.println("PATH: Token match");
        isAuthenticated = true;
        authAttempts    = 0;
        SerialBT.println("AUTH_OK");
        Serial.println("SENT: AUTH_OK");
        sendSensorData();
    } else {
        Serial.println("PATH: Token mismatch");
        authAttempts++;
        Serial.printf("Auth FAIL %d/%d\n", authAttempts, MAX_AUTH_ATTEMPTS);
        SerialBT.println("AUTH_FAIL");

        if (authAttempts >= MAX_AUTH_ATTEMPTS) {
            Serial.println("Lockout — disconnecting.");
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
    prefs.remove(KEY_MAC);
    prefs.remove(KEY_TOKEN);
    prefs.end();

    pairedMAC       = "";
    authToken       = "";
    isPaired        = false;
    isAuthenticated = false;
    authAttempts    = 0;
    authTimedOut    = false;
    clientMAC       = "";
    sppOpened       = false;

    for (int i = 0; i < 3; i++) {
        digitalWrite(LED_PIN, HIGH); delay(150);
        digitalWrite(LED_PIN, LOW);  delay(150);
    }

    Serial.println("Reset done. Waiting for first pair.");
}

// ============================================================
// SPP CALLBACK — ISR-safe, no Serial/String operations
// Store bytes as-is to match Android MAC format
// ============================================================
extern "C" void spp_callback(esp_spp_cb_event_t event, esp_spp_cb_param_t *param) {
    switch (event) {
        case ESP_SPP_SRV_OPEN_EVT:
        case ESP_SPP_OPEN_EVT: {
            uint8_t *bda = (event == ESP_SPP_SRV_OPEN_EVT)
                           ? param->srv_open.rem_bda
                           : param->open.rem_bda;
            // Store bytes as-is — matches Android getRemoteDevice() format
            sprintf(pendingMAC, "%02X:%02X:%02X:%02X:%02X:%02X",
                    bda[0], bda[1], bda[2], bda[3], bda[4], bda[5]);
            sppConnectFlag = true;
            break;
        }

        case ESP_SPP_CLOSE_EVT:
            sppDisconnectFlag = true;
            break;

        default:
            break;
    }
}