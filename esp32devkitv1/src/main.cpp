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
String   xorBase64Decode(String input);
String   xorBase64Encode(String input);
extern "C" void spp_callback(esp_spp_cb_event_t event, esp_spp_cb_param_t *param);

// ─── Hardware ───────────────────────────────────────────────
#define RESET_PIN   0
#define LED_PIN     2

// ─── Security ───────────────────────────────────────────────
// Same 16-byte key as Android. NOT high security, just obfuscation.
const uint8_t XOR_KEY[16] = {0x42, 0x13, 0xA7, 0x9F, 0xE2, 0x88, 0x31, 0x5C,
                             0x77, 0xDD, 0x04, 0xB6, 0x1A, 0x3E, 0xF0, 0x69};

// ─── Storage ────────────────────────────────────────────────
BluetoothSerial SerialBT;
Preferences     prefs;

const char* NS          = "secure";
const char* KEY_MAC     = "pairedMAC";
const char* KEY_TOKEN   = "authToken";

// ─── Persistent state ──────────────────────────────────────
String  pairedMAC  = "";
String  authToken  = "";      // raw 32-char hex token, decrypted in memory
bool    isPaired   = false;

// ─── Per-connection state ─────────────────────────────────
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
        
        // Read up to 3 bytes
        for (int j = 0; j < 3 && i < len; j++) {
            buf = (buf << 8) | input[i++];
            bytes++;
        }
        
        // Add padding if needed
        int pad = 3 - bytes;
        buf <<= (pad * 8);
        
        out += BASE64_CHARS[(buf >> 18) & 0x3F];
        out += BASE64_CHARS[(buf >> 12) & 0x3F];
        out += (pad >= 2) ? '=' : BASE64_CHARS[(buf >> 6) & 0x3F];
        out += (pad >= 1) ? '=' : BASE64_CHARS[buf & 0x3F];
    }
    return out;
}

/** Base64-decode, then XOR to recover original string */
String xorBase64Decode(String input) {
    input.trim();  // Remove whitespace first
    uint8_t decoded[64];
    int decodedLen = base64Decode(input.c_str(), decoded, sizeof(decoded));
    
    String out;
    out.reserve(decodedLen);
    for (int i = 0; i < decodedLen; i++) {
        out += (char)(decoded[i] ^ XOR_KEY[i % 16]);
    }
    return out;
}

/** XOR the bytes, then Base64-encode for safe storage/transmission */
String xorBase64Encode(String input) {
    int len = input.length();
    uint8_t xored[64];
    for (int i = 0; i < len; i++) {
        xored[i] = (uint8_t)(input[i] ^ XOR_KEY[i % 16]);
    }
    String encoded = base64Encode(xored, len);
    encoded.trim();  // Remove any trailing whitespace
    return encoded;
}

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

    // ── Bluetooth ────────────────────────────────────────────
    // IMPORTANT: SerialBT.begin() registers its own internal SPP callback.
    // Registering ours *before* begin() meant begin() immediately overwrote
    // it, so spp_callback() (and therefore pendingMAC / clientMAC) never
    // actually fired — this was why clientMAC was always empty and every
    // connection looked like a first pair. register_callback() is the
    // public API meant for adding a callback *alongside* the library's own,
    // and it must be called AFTER begin().
    if (!SerialBT.begin("EVBatteryMonitor")) {
        Serial.println("ERROR: SerialBT.begin() failed");
    } else {
        Serial.println("Bluetooth ready: EVBatteryMonitor");
    }
    SerialBT.register_callback(spp_callback);

    Serial.println("Waiting for connection...");
}

// ============================================================
// MAIN LOOP
// ============================================================
void loop() {
    // ── Process SPP callback flags ───────────────────────────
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

    // The app encodes the token with the same XOR+Base64 scheme before
    // sending it, so we decode it back to plain text here before comparing
    // or storing it. The same scheme is also used to obfuscate the token
    // at rest in NVS (see prefs.putString(KEY_TOKEN, ...) below).
    String received = line.substring(5);
    received.trim();
    String decrypted = xorBase64Decode(received);

    Serial.println("Encoded token: [" + received + "]");
    Serial.println("Decoded token: [" + decrypted + "]");
    Serial.println("isPaired: " + String(isPaired ? "true" : "false"));
    Serial.println("clientMAC: [" + clientMAC + "]");
    Serial.println("pairedMAC: [" + pairedMAC + "]");

    // ── First pair: NVS is empty ─────────────────────────────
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
        return;
    }

    // ── MAC check: reject unknown devices ────────────────────
    if (isPaired && !clientMAC.equals("") && !clientMAC.equals(pairedMAC)) {
        Serial.println("REJECT: MAC mismatch");
        Serial.println("Expected: " + pairedMAC + ", Got: " + clientMAC);
        SerialBT.println("AUTH_FAIL");
        delay(300);
        SerialBT.disconnect();
        return;
    }

    // ── Token check ──────────────────────────────────────────
    if (decrypted.equals(authToken)) {
        Serial.println("PATH: Token match");
        isAuthenticated = true;
        authAttempts = 0;
        SerialBT.println("AUTH_OK");
        Serial.println("SENT: AUTH_OK");
        sendSensorData();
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
// SPP CALLBACK
// ============================================================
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