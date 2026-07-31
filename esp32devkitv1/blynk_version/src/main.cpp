// ============================================================
// EV Battery Theft Detection - BLYNK VERSION (WiFi + Blynk)
// ============================================================
#include <Arduino.h>
#include <BluetoothSerial.h>
#include <Preferences.h>
#include "esp_spp_api.h"
#include "esp_bt_main.h"
#include "esp_system.h"

// ============================================================
// BLYNK INCLUDES (ONLY FOR BLYNK VERSION)
// ============================================================
#define BLYNK_TEMPLATE_ID "<BLYNK_DASHBOARD_TEMPLATE_ID>"
#define BLYNK_TEMPLATE_NAME "EV Battery Theft Detection"
#define BLYNK_AUTH_TOKEN "<INSERT_BLYNK_DASHBOARD_TOKEN>"

#include <WiFi.h>
#include <BlynkSimpleEsp32.h>
#include <SPI.h>
#include <MFRC522.h>
#include <cmath>

// ============================================================
// PIN DEFINITIONS
// ============================================================
#define TRIG_PIN        32
#define ECHO_PIN        33
#define BUZZER_PIN      25
#define ALARM_LED_PIN   26
#define BT_STATUS_LED   2
#define TAMPER_PIN      13
#define BATTERY_PIN     14
#define RFID_RST        5
#define RFID_SS         4
#define RESET_PIN       0

char ssid[] = "Wokwi-GUEST";
char pass[] = "";

MFRC522 rfid(RFID_SS, RFID_RST);
WidgetTerminal terminal(V9);

// ============================================================
// BLUETOOTH AUTH CODE
// ============================================================
BluetoothSerial SerialBT;
Preferences prefs;

const char* NS          = "secure";
const char* KEY_MAC     = "pairedMAC";
const char* KEY_TOKEN   = "authToken";

const uint8_t XOR_KEY[16] = {0x42, 0x13, 0xA7, 0x9F, 0xE2, 0x88, 0x31, 0x5C,
                             0x77, 0xDD, 0x04, 0xB6, 0x1A, 0x3E, 0xF0, 0x69};

String pairedMAC  = "";
String authToken  = "";
bool   isPaired   = false;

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

// ============================================================
// SHARED SYSTEM STATE
// ============================================================
enum SystemState {
  ARMED,
  GRACE_PERIOD,
  MAINTENANCE,
  ALARM
};

SystemState state = ARMED;
String stateString = "ARMED";

unsigned long stateTimerStart = 0UL;
const unsigned long MAINTENANCE_MS = 600000UL;
const unsigned long GRACE_MS       = 10000UL;

unsigned long lastBlinkToggle = 0UL;
const unsigned long BLINK_INTERVAL_ARMED = 0UL;
const unsigned long BLINK_INTERVAL_GRACE = 500UL;
const unsigned long BLINK_INTERVAL_ALARM = 200UL;

unsigned long lastToneToggle = 0UL;
bool alarmToneActive = false;
bool ledState = LOW;

unsigned long lastTamperChange = 0UL;
const unsigned long TAMPER_DEBOUNCE_MS = 50UL;
bool tamperStableState = HIGH;
bool tamperLastRead = HIGH;

bool alarmLatch = false;

float  dist          = 25.0f;
bool   battPresent   = true;
bool   compartClosed = true;
bool   alarmActive   = false;
String mode          = "ARMED";

bool   globalLidClosed       = true;
bool   globalBatteryPresent  = true;
bool   globalBatteryDetected = true;
float  globalDistance        = 0.0;

const byte blueCard[4]  = {0x01, 0x02, 0x03, 0x04};
const byte greenCard[4] = {0x11, 0x22, 0x33, 0x44};

// ============================================================
// FUNCTION PROTOTYPES
// ============================================================
void handleAuthLine(String line);
void handleCommand(String command);
void sendSensorData();
void resetPairing();
String xorBase64Decode(String input);
String xorBase64Encode(String input);
extern "C" void spp_callback(esp_spp_cb_event_t event, esp_spp_cb_param_t *param);

void updateDashboard(bool lidClosed, bool batteryPresent, bool batteryDetected, float distance);
void processRFID();
float getDistance();
bool readTamperDebounced();
bool elapsed(unsigned long start, unsigned long duration);
int checkRFID();
void runStateMachine(bool lidClosed, bool batteryPresent, bool batteryDetected);

// ============================================================
// BASE64 + XOR HELPERS
// ============================================================
static const char BASE64_CHARS[] = 
    "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";

int base64Decode(const char* input, uint8_t* output, int maxLen) {
    int len = strlen(input);
    int pad = 0;
    if (len > 0 && input[len-1] == '=') pad++;
    if (len > 1 && input[len-2] == '=') pad++;
    
    int outLen = 0;
    uint32_t buf = 0;
    int bits = 0;
    
    for (int i = 0; i < len - pad; i++) {
        const char* p = strchr(BASE64_CHARS, input[i]);
        if (!p) continue;
        buf = (buf << 6) | (p - BASE64_CHARS);
        bits += 6;
        if (bits >= 8) {
            bits -= 8;
            if (outLen < maxLen) output[outLen++] = (buf >> bits) & 0xFF;
        }
    }
    return outLen;
}

String base64Encode(const uint8_t* input, int len) {
    String out;
    out.reserve(((len + 2) / 3) * 4);
    
    int i = 0;
    while (i < len) {
        uint32_t buf = 0;
        int bytes = 0;
        
        for (int j = 0; j < 3 && i < len; j++) {
            buf = (buf << 8) | input[i++];
            bytes++;
        }
        
        int pad = 3 - bytes;
        buf <<= (pad * 8);
        
        out += BASE64_CHARS[(buf >> 18) & 0x3F];
        out += BASE64_CHARS[(buf >> 12) & 0x3F];
        out += (pad >= 2) ? '=' : BASE64_CHARS[(buf >> 6) & 0x3F];
        out += (pad >= 1) ? '=' : BASE64_CHARS[buf & 0x3F];
    }
    return out;
}

String xorBase64Decode(String input) {
    input.trim();
    uint8_t decoded[64];
    int decodedLen = base64Decode(input.c_str(), decoded, sizeof(decoded));
    
    String out;
    out.reserve(decodedLen);
    for (int i = 0; i < decodedLen; i++) {
        out += (char)(decoded[i] ^ XOR_KEY[i % 16]);
    }
    return out;
}

String xorBase64Encode(String input) {
    int len = input.length();
    uint8_t xored[64];
    for (int i = 0; i < len; i++) {
        xored[i] = (uint8_t)(input[i] ^ XOR_KEY[i % 16]);
    }
    String encoded = base64Encode(xored, len);
    encoded.trim();
    return encoded;
}

// ============================================================
// UPDATE DASHBOARD
// ============================================================
void updateDashboard(bool lidClosed, bool batteryPresent, bool batteryDetected, float distance) {
    static bool lastBatteryOK      = !batteryPresent;
    static bool lastLidClosed      = !lidClosed;
    static bool lastAlarm          = false;
    static float lastDistance      = -1000.0;
    static String lastState        = "";

    bool batteryOK = batteryPresent && batteryDetected;

    if (batteryOK != lastBatteryOK) {
        lastBatteryOK = batteryOK;
        Blynk.virtualWrite(V0, batteryOK);
        Blynk.virtualWrite(V6, batteryOK);
    }

    if (lidClosed != lastLidClosed) {
        lastLidClosed = lidClosed;
        Blynk.virtualWrite(V1, lidClosed);
        Blynk.virtualWrite(V5, lidClosed);
    }

    bool alarm = (state == ALARM);
    if (alarm != lastAlarm) {
        lastAlarm = alarm;
        Blynk.virtualWrite(V2, alarm);
    }

    if (fabs(distance - lastDistance) > 1.0) {
        lastDistance = distance;
        Blynk.virtualWrite(V3, distance);
    }

    if (stateString != lastState) {
        lastState = stateString;
        Blynk.virtualWrite(V4, stateString);
    }
}

// ============================================================
// BLYNK BUTTONS
// ============================================================
BLYNK_WRITE(V7) {
    if (param.asInt()) {
        Serial.println("Blynk: Maintenance Mode");
        terminal.println("Blynk: Maintenance Mode");
        terminal.flush();

        state = MAINTENANCE;
        stateString = "MAINTENANCE";
        stateTimerStart = millis();

        digitalWrite(BUZZER_PIN, LOW);
        digitalWrite(ALARM_LED_PIN, LOW);
        alarmLatch = false;
        alarmToneActive = false;
        noTone(BUZZER_PIN);

        updateDashboard(globalLidClosed, globalBatteryPresent, globalBatteryDetected, globalDistance);
    }
}

BLYNK_WRITE(V8) {
    if (param.asInt()) {
        Serial.println("Blynk: Arm System");
        terminal.println("Blynk: Arm System");
        terminal.flush();

        state = ARMED;
        stateString = "ARMED";

        digitalWrite(BUZZER_PIN, LOW);
        digitalWrite(ALARM_LED_PIN, LOW);
        alarmLatch = false;
        alarmToneActive = false;
        noTone(BUZZER_PIN);
        ledState = LOW;

        updateDashboard(globalLidClosed, globalBatteryPresent, globalBatteryDetected, globalDistance);
    }
}

// ============================================================
// SENSOR FUNCTIONS
// ============================================================
float getDistance() {
    const unsigned long PULSE_TIMEOUT_US = 30000UL;
    digitalWrite(TRIG_PIN, LOW);
    delayMicroseconds(2);
    digitalWrite(TRIG_PIN, HIGH);
    delayMicroseconds(10);
    digitalWrite(TRIG_PIN, LOW);

    long duration = pulseIn(ECHO_PIN, HIGH, PULSE_TIMEOUT_US);
    if (duration <= 0) return -1.0f;
    return (duration * 0.034f) / 2.0f;
}

bool readTamperDebounced() {
    bool raw = digitalRead(TAMPER_PIN);
    if (raw != tamperLastRead) {
        lastTamperChange = millis();
        tamperLastRead = raw;
    }
    if (millis() - lastTamperChange >= TAMPER_DEBOUNCE_MS) {
        tamperStableState = raw;
    }
    return tamperStableState;
}

bool elapsed(unsigned long start, unsigned long duration) {
    return (millis() - start) >= duration;
}

// ============================================================
// RFID FUNCTIONS
// ============================================================
int checkRFID() {
    if (!rfid.PICC_IsNewCardPresent()) return 0;
    if (!rfid.PICC_ReadCardSerial()) return 0;

    Serial.print("Card UID: ");
    terminal.print("Card UID: ");
    for (byte i = 0; i < rfid.uid.size; i++) {
        if (rfid.uid.uidByte[i] < 0x10) {
            Serial.print("0");
            terminal.print("0");
        }
        Serial.print(rfid.uid.uidByte[i], HEX);
        terminal.print(rfid.uid.uidByte[i], HEX);
        Serial.print(" ");
        terminal.print(" ");
    }
    Serial.println();
    terminal.println();
    terminal.flush();

    if (rfid.uid.size >= 4) {
        bool match = true;
        for (byte j = 0; j < 4; j++) {
            if (rfid.uid.uidByte[j] != blueCard[j]) { match = false; break; }
        }
        if (match) {
            rfid.PICC_HaltA();
            rfid.PCD_StopCrypto1();
            return 1;
        }

        match = true;
        for (byte j = 0; j < 4; j++) {
            if (rfid.uid.uidByte[j] != greenCard[j]) { match = false; break; }
        }
        if (match) {
            rfid.PICC_HaltA();
            rfid.PCD_StopCrypto1();
            return 2;
        }
    }

    rfid.PICC_HaltA();
    rfid.PCD_StopCrypto1();
    return 0;
}

void processRFID() {
    int cardType = checkRFID();

    if (cardType == 1) {
        Serial.println(">> Blue Card: Entering Maintenance Mode (10 minutes)");
        terminal.println(">> Blue Card: Entering Maintenance Mode (10 minutes)");
        terminal.flush();

        digitalWrite(BUZZER_PIN, LOW);
        digitalWrite(ALARM_LED_PIN, LOW);
        state = MAINTENANCE;
        stateString = "MAINTENANCE";
        stateTimerStart = millis();
        alarmLatch = false;
        alarmToneActive = false;
        noTone(BUZZER_PIN);

        updateDashboard(globalLidClosed, globalBatteryPresent, globalBatteryDetected, globalDistance);
    }

    if (cardType == 2) {
        if (state == MAINTENANCE || state == ALARM) {
            Serial.println(">> Green Card: System ARMED");
            terminal.println(">> Green Card: System ARMED");
            terminal.flush();

            state = ARMED;
            stateString = "ARMED";
            digitalWrite(BUZZER_PIN, LOW);
            digitalWrite(ALARM_LED_PIN, LOW);
            alarmLatch = false;
            alarmToneActive = false;
            noTone(BUZZER_PIN);
            ledState = LOW;
        } else {
            Serial.println(">> Green Card: System already ARMED");
            terminal.println(">> Green Card: System already ARMED");
            terminal.flush();
        }

        updateDashboard(globalLidClosed, globalBatteryPresent, globalBatteryDetected, globalDistance);
    }
}

// ============================================================
// STATE MACHINE
// ============================================================
void runStateMachine(bool lidClosed, bool batteryPresent, bool batteryDetected) {
    switch (state) {

        case ARMED:
            if (ledState != LOW) {
                ledState = LOW;
                digitalWrite(ALARM_LED_PIN, LOW);
            }

            if (!lidClosed) {
                Serial.println(">> TAMPER: Lid opened!");
                terminal.println(">> TAMPER: Lid opened!");
                terminal.flush();

                state = GRACE_PERIOD;
                stateString = "GRACE";
                stateTimerStart = millis();
            }
            break;

        case GRACE_PERIOD:
            if (millis() - lastBlinkToggle >= BLINK_INTERVAL_GRACE) {
                lastBlinkToggle = millis();
                ledState = !ledState;
                digitalWrite(ALARM_LED_PIN, ledState ? HIGH : LOW);
            }

            if (lidClosed) {
                Serial.println(">> Lid closed - Grace cancelled");
                terminal.println(">> Lid closed - Grace cancelled");
                terminal.flush();

                state = ARMED;
                stateString = "ARMED";
                digitalWrite(ALARM_LED_PIN, LOW);
                ledState = LOW;
                break;
            }

            if (elapsed(stateTimerStart, GRACE_MS)) {
                if (!batteryPresent || !batteryDetected) {
                    Serial.println(">> ALARM: Battery removed!");
                    terminal.println(">> ALARM: Battery removed!");
                    terminal.flush();

                    state = ALARM;
                    stateString = "ALARM";
                    alarmLatch = true;
                    lastBlinkToggle = millis();
                    lastToneToggle = millis();
                    alarmToneActive = false;
                } else {
                    Serial.println(">> Battery present - Resuming ARMED");
                    terminal.println(">> Battery present - Resuming ARMED");
                    terminal.flush();

                    state = ARMED;
                    stateString = "ARMED";
                    digitalWrite(ALARM_LED_PIN, LOW);
                    ledState = LOW;
                }
            }
            break;

        case MAINTENANCE:
            digitalWrite(BUZZER_PIN, LOW);
            digitalWrite(ALARM_LED_PIN, LOW);
            ledState = LOW;

            if (elapsed(stateTimerStart, MAINTENANCE_MS)) {
                Serial.println(">> Maintenance expired - ARMED");
                terminal.println(">> Maintenance expired - ARMED");
                terminal.flush();

                state = ARMED;
                stateString = "ARMED";
            }
            break;

        case ALARM:
            if (millis() - lastBlinkToggle >= BLINK_INTERVAL_ALARM) {
                lastBlinkToggle = millis();
                ledState = !ledState;
                digitalWrite(ALARM_LED_PIN, ledState ? HIGH : LOW);
            }

            if (!alarmToneActive) {
                tone(BUZZER_PIN, 4000);
                alarmToneActive = true;
                lastToneToggle = millis();
            } else {
                if (millis() - lastToneToggle >= 150UL) {
                    lastToneToggle = millis();
                    static bool high = true;
                    high = !high;
                    if (high) tone(BUZZER_PIN, 4000);
                    else tone(BUZZER_PIN, 3000);
                }
            }
            break;
    }
}

// ============================================================
// BLUETOOTH / AUTH FUNCTIONS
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
        state = ARMED;
        stateString = "ARMED";
        Serial.println("Mode → ARMED");
        sendSensorData();
        updateDashboard(globalLidClosed, globalBatteryPresent, globalBatteryDetected, globalDistance);
    } else if (cmd.equals("MAINTENANCE")) {
        mode = "MAINTENANCE";
        alarmActive = false;
        state = MAINTENANCE;
        stateString = "MAINTENANCE";
        stateTimerStart = millis();
        Serial.println("Mode → MAINTENANCE");
        sendSensorData();
        updateDashboard(globalLidClosed, globalBatteryPresent, globalBatteryDetected, globalDistance);
    } else if (cmd.equals("TRIGGER_ALARM")) {
        alarmActive = true;
        mode = "ALARM";
        state = ALARM;
        stateString = "ALARM";
        Serial.println("ALARM triggered");
        sendSensorData();
        updateDashboard(globalLidClosed, globalBatteryPresent, globalBatteryDetected, globalDistance);
    } else if (cmd.equals("RESET")) {
        mode = "ARMED";
        alarmActive = false;
        battPresent = true;
        compartClosed = true;
        dist = 25.0f;
        state = ARMED;
        stateString = "ARMED";
        Serial.println("System reset");
        sendSensorData();
        updateDashboard(globalLidClosed, globalBatteryPresent, globalBatteryDetected, globalDistance);
    } else {
        Serial.println("Unknown command: " + cmd);
        SerialBT.println("{\"error\":\"unknown_command\"}");
    }
}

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
    String decrypted = xorBase64Decode(received);

    Serial.println("Encoded token: [" + received + "]");
    Serial.println("Decoded token: [" + decrypted + "]");
    Serial.println("isPaired: " + String(isPaired ? "true" : "false"));
    Serial.println("clientMAC: [" + clientMAC + "]");
    Serial.println("pairedMAC: [" + pairedMAC + "]");

    if (!isPaired || authToken.equals("")) {
        Serial.println("PATH: First pair");
        authToken = decrypted;
        pairedMAC = clientMAC;

        prefs.begin(NS, false);
        prefs.putString(KEY_TOKEN, xorBase64Encode(authToken));
        prefs.putString(KEY_MAC,   pairedMAC);
        prefs.end();

        isPaired = true;
        Serial.println("Saved token (encrypted) and MAC: " + pairedMAC);

        isAuthenticated = true;
        authAttempts = 0;
        SerialBT.println("AUTH_NEW_OK");
        Serial.println("SENT: AUTH_NEW_OK");
        sendSensorData();
        updateDashboard(globalLidClosed, globalBatteryPresent, globalBatteryDetected, globalDistance);
        return;
    }

    if (isPaired && !clientMAC.equals("") && !clientMAC.equals(pairedMAC)) {
        Serial.println("REJECT: MAC mismatch");
        Serial.println("Expected: " + pairedMAC + ", Got: " + clientMAC);
        SerialBT.println("AUTH_FAIL");
        delay(300);
        SerialBT.disconnect();
        return;
    }

    if (decrypted.equals(authToken)) {
        Serial.println("PATH: Token match");
        isAuthenticated = true;
        authAttempts = 0;
        SerialBT.println("AUTH_OK");
        Serial.println("SENT: AUTH_OK");
        sendSensorData();
        updateDashboard(globalLidClosed, globalBatteryPresent, globalBatteryDetected, globalDistance);
    } else {
        Serial.println("PATH: Token mismatch");
        Serial.println("Expected: [" + authToken + "]");
        Serial.println("Got:      [" + decrypted + "]");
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
        digitalWrite(BT_STATUS_LED, HIGH); delay(150);
        digitalWrite(BT_STATUS_LED, LOW);  delay(150);
    }

    Serial.println("Reset done. Waiting for first pair.");
}

extern "C" void spp_callback(esp_spp_cb_event_t event, esp_spp_cb_param_t *param) {
    switch (event) {
        case ESP_SPP_SRV_OPEN_EVT:
        case ESP_SPP_OPEN_EVT: {
            uint8_t *bda = (event == ESP_SPP_SRV_OPEN_EVT)
                           ? param->srv_open.rem_bda
                           : param->open.rem_bda;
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

// ============================================================
// SETUP
// ============================================================
void setup() {
    Serial.begin(115200);
    delay(100);
    Serial.println("\n=== EV Battery Monitor ===");

    pinMode(RESET_PIN, INPUT_PULLUP);
    pinMode(BT_STATUS_LED, OUTPUT);
    pinMode(TRIG_PIN, OUTPUT);
    pinMode(ECHO_PIN, INPUT);
    pinMode(BUZZER_PIN, OUTPUT);
    pinMode(ALARM_LED_PIN, OUTPUT);
    pinMode(TAMPER_PIN, INPUT_PULLUP);
    pinMode(BATTERY_PIN, INPUT_PULLUP);
    digitalWrite(BUZZER_PIN, LOW);
    digitalWrite(ALARM_LED_PIN, LOW);
    digitalWrite(BT_STATUS_LED, LOW);

    SPI.begin();
    rfid.PCD_Init();

    prefs.begin(NS, true);
    pairedMAC = prefs.getString(KEY_MAC, "");
    String encryptedToken = prefs.getString(KEY_TOKEN, "");
    prefs.end();

    if (encryptedToken != "") {
        authToken = xorBase64Decode(encryptedToken);
    }

    if (pairedMAC != "" && authToken != "") {
        isPaired = true;
        Serial.println("Paired MAC loaded: " + pairedMAC);
        Serial.println("Token loaded from NVS.");
    } else {
        Serial.println("No paired MAC — first connection will pair.");
    }

    if (!SerialBT.begin("EVBatteryMonitor")) {
        Serial.println("ERROR: SerialBT.begin() failed");
    } else {
        Serial.println("Bluetooth ready: EVBatteryMonitor");
    }
    SerialBT.register_callback(spp_callback);

    WiFi.begin(ssid, pass);
    int wifiAttempts = 0;
    while (WiFi.status() != WL_CONNECTED && wifiAttempts < 20) {
        delay(500);
        wifiAttempts++;
        Serial.print(".");
    }
    if (WiFi.status() == WL_CONNECTED) {
        Serial.println("\nWiFi Connected!");
    } else {
        Serial.println("\nWiFi Connection Failed!");
    }

    Blynk.config(BLYNK_AUTH_TOKEN);
    Blynk.connect();

    if (Blynk.connected()) {
        Serial.println("Blynk Connected!");
        terminal.println("Blynk Connected!");
    } else {
        Serial.println("Blynk NOT Connected!");
        terminal.println("Blynk NOT Connected!");
    }
    terminal.flush();

    Serial.println("=== Battery Monitor System ===");
    terminal.println("=== Battery Monitor System ===");
    terminal.println("Blue Card = Enter Maintenance Mode");
    terminal.println("Green Card = Exit Maintenance & Arm System");
    terminal.flush();

    Serial.println("Waiting for connection...");
}

// ============================================================
// MAIN LOOP
// ============================================================
void loop() {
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

    if (!SerialBT.hasClient()) {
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
            digitalWrite(BT_STATUS_LED, !digitalRead(BT_STATUS_LED));
        }
    }

    if (SerialBT.hasClient()) {
        digitalWrite(BT_STATUS_LED, HIGH);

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

        // ============================================================
        // SEND DATA EVERY 2 SECONDS
        // ============================================================
        if (isAuthenticated) {
            static unsigned long lastSend = 0;
            if (millis() - lastSend > 2000) {
                lastSend = millis();

                // ============================================================
                // SIMULATION MODE (ACTIVE BY DEFAULT) START
                // ============================================================
                // This generates fake data for testing the app and Blynk.
                // Values change automatically every 2 seconds.
                // ============================================================
                
                // Distance slowly increases from 20cm to 40cm, then resets
                dist += 0.5f;
                if (dist > 40.0f) dist = 20.0f;

                // Toggle battery every 5th tick (~10 seconds)
                static int tick = 0;
                tick++;
                if (tick % 5 == 0) battPresent = !battPresent;

                // Toggle compartment every 7th tick (~14 seconds)
                if (tick % 7 == 0) compartClosed = !compartClosed;
                
                // ============================================================
                // SIMULATION MODE BLOCK END
                // ============================================================

                // ============================================================
                // REAL HARDWARE MODE (COMMENTED OUT)
                // ============================================================
                // To use real hardware:
                // 1. Comment out the simulation block above
                // 2. Uncomment the block below
                // 3. Make sure sensors are connected to the correct pins
                // 4. Upload the code
                // ============================================================
                /*
                // Read real sensors
                dist = getDistance();                        // HC-SR04 ultrasonic
                battPresent = (digitalRead(BATTERY_PIN) == LOW);  // Hall sensor / push button
                compartClosed = (readTamperDebounced() == LOW);   // Tamper switch

                // Auto-trigger alarm if battery missing AND compartment open
                if (!battPresent && !compartClosed && state != MAINTENANCE) {
                    state = ALARM;
                    stateString = "ALARM";
                    alarmActive = true;
                }
                */

                // ============================================================
                // SEND DATA TO ANDROID APP AND BLYNK
                // ============================================================
                sendSensorData();                    // Sends JSON over Bluetooth
                updateDashboard(globalLidClosed, 
                                globalBatteryPresent, 
                                globalBatteryDetected, 
                                globalDistance);      // Updates Blynk
            }
        }
    }

    Blynk.run();

    // ============================================================
    // READ SENSORS FOR STATE MACHINE
    // ============================================================
    // In simulation mode, these values are updated by the simulation block
    // In real hardware mode, these read actual sensors
    // ============================================================
    bool lidClosed        = (readTamperDebounced() == LOW);
    bool batteryPresent   = (digitalRead(BATTERY_PIN) == LOW);
    float distance        = getDistance();
    bool batteryDetected  = (distance > 2.0 && distance < 30.0);

    globalLidClosed       = lidClosed;
    globalBatteryPresent  = batteryPresent;
    globalBatteryDetected = batteryDetected;
    globalDistance        = distance;

    // RFID and state machine (unchanged)
    processRFID();
    runStateMachine(lidClosed, batteryPresent, batteryDetected);
    updateDashboard(lidClosed, batteryPresent, batteryDetected, distance);

    delay(10);
}