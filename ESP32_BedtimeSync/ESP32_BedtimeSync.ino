#include <WiFi.h>
#include <HTTPClient.h>
#include <time.h>
#include <stdlib.h>

// 1 = test (10 s, reminder 1 min early); 0 = normal (5 min).
#define TEST_MODE 0
#if TEST_MODE
const uint32_t COUNTDOWN_MS = 10000UL;
const int REMINDER_MINUTES = 1;
#else
const uint32_t COUNTDOWN_MS = 300000UL;
const int REMINDER_MINUTES = 5;
#endif

// Replace with the Wi-Fi network and current HTTP server address.
const char* WIFI_SSID = "YOUR_WIFI_SSID";
const char* WIFI_PASSWORD = "YOUR_WIFI_PASSWORD";
const char* AWAKE_URL = "http://192.168.1.100:8767/awake";

// Android sends minutes since midnight; -1 disables, -2 means not received yet.
int targetMinutes = -2;

// Existing STM32 UART connection (3.3 V logic, common GND).
#define RXD1 13
#define TXD1 14
HardwareSerial STM32Serial(1);

bool available = false;         // Valid HTTP decision available
bool demoDecision = false;
String usedDemoEvent;
bool demoRound = false;
bool awake = false;             // TRUE = using phone
bool wifiWasConnected = false;
String lastEvent;
uint32_t lastPoll = 0;
uint32_t lastReconnect = 0;
uint32_t lastTimeSend = 0;
int lastReminderDate = -1;

bool monitoringActive = false; // Latches at target time until reset or schedule change
bool alarmActive = false;      // A countdown round is running
uint32_t alarmStart = 0;

// Existing ReceiveToIdle DMA protocol: no newline, separate frames.
void sendFrame(const char* data)
{
    STM32Serial.print(data);
    STM32Serial.flush();
    delay(50);
}

void invalidate(const char* reason)
{
    if (available)
        Serial.printf("UNAVAILABLE: %s\n", reason);
    available = false;
    awake = false;
    demoDecision = false;
}

// Parse the separate HTTP header without changing TRUE/FALSE response body.
void applyBedtimeHeader(const String& value)
{
    if (value.length() == 0 || value.length() > 4) return;
    char* end = nullptr;
    long next = strtol(value.c_str(), &end, 10);
    if (end == value.c_str() || *end != '\0' || next < -1 || next > 1439) return;
    if (next == targetMinutes) return;

    bool hadSchedule = targetMinutes != -2;
    targetMinutes = (int)next;
    monitoringActive = false;
    alarmActive = false;
    lastReminderDate = -1;
    // Reset an old reminder or countdown when Android changes/disables the schedule.
    if (hadSchedule) sendFrame("0");
    if (targetMinutes == -1)
        Serial.println("BEDTIME SYNC: disabled (int=-1)");
    else
        Serial.printf("BEDTIME SYNC: %02d:%02d (int=%d)\n",
                      targetMinutes / 60, targetMinutes % 60, targetMinutes);
}

// Preserve the partner's HTTP contract: status 200, event header, TRUE/FALSE.
void pollPhone()
{
    uint32_t now = millis();
    if (WiFi.status() != WL_CONNECTED)
    {
        wifiWasConnected = false;
        invalidate("WiFi disconnected");
        if (now - lastReconnect >= 10000UL)
        {
            lastReconnect = now;
            WiFi.reconnect();
        }
        return;
    }

    if (!wifiWasConnected)
    {
        wifiWasConnected = true;
        Serial.print("WiFi connected. IP: ");
        Serial.println(WiFi.localIP());
    }

    if (now - lastPoll < 1000UL)
        return;
    lastPoll = now;

    WiFiClient client;
    HTTPClient http;
    if (!http.begin(client, AWAKE_URL))
    {
        invalidate("HTTP begin failed");
        return;
    }
    http.setConnectTimeout(1500);
    http.setTimeout(1500);
    const char* keys[] = {"X-Vision-Event", "X-Sleep-Bedtime-Minutes", "X-Vision-Demo"};
    http.collectHeaders(keys, 3);
    int code = http.GET();
    String result, event, bedtimeHeader;
    bool nextDemo = false;
    if (code == 200 || code == 503)
        bedtimeHeader = http.header("X-Sleep-Bedtime-Minutes");
    if (code == 200)
    {
        result = http.getString();
        result.trim();
        event = http.header("X-Vision-Event");
        nextDemo = http.header("X-Vision-Demo") == "1";
    }
    http.end();
    // A 503 can still carry a valid schedule while AI is unavailable.
    applyBedtimeHeader(bedtimeHeader);

    if (code != 200 || event.length() == 0 ||
        (result != "TRUE" && result != "FALSE"))
    {
        invalidate("HTTP failure or invalid decision");
        static uint32_t lastWarning = 0;
        if (millis() - lastWarning >= 5000UL)
        {
            lastWarning = millis();
            Serial.printf("Waiting for valid decision (HTTP %d)\n", code);
        }
        return;
    }

    bool nextAwake = (result == "TRUE");
    if (!available || nextAwake != awake || event != lastEvent)
    {
        Serial.print("PHONE: ");
        Serial.println(result);
        Serial.print("EVENT: ");
        Serial.println(event);
    }
    available = true;
    demoDecision = nextDemo;
    awake = nextAwake;
    lastEvent = event;
}

void startAlarmRound()
{
    alarmActive = true;
    // Time reference near the UART transmission; STM32 has its own timer.
    alarmStart = millis();
    sendFrame("1");
    Serial.println("ANGRY MODE - Start countdown");
}

void stopAlarm()
{
    alarmActive = false;
    sendFrame("0");
    // Deliberately do NOT clear monitoringActive.
    Serial.println("NORMAL MODE - Keep monitoring");
}

void setup()
{
    Serial.begin(115200);
    STM32Serial.begin(115200, SERIAL_8N1, RXD1, TXD1);
    WiFi.mode(WIFI_STA);
    WiFi.setAutoReconnect(true);
    WiFi.begin(WIFI_SSID, WIFI_PASSWORD);
    configTime(28800, 0, "pool.ntp.org", "time.google.com");
    Serial.println("Sleep Monitor - Waiting for Android bedtime sync");
    Serial.printf("Countdown: %lu ms; reminder: %d min early\n",
                  (unsigned long)COUNTDOWN_MS, REMINDER_MINUTES);
}

void loop()
{
    // Always update phone state; do not cancel an active round halfway.
    pollPhone();
    bool phoneInUse = available && awake && !demoDecision;

    struct tm timeinfo;
    if (getLocalTime(&timeinfo, 20))
    {
        uint32_t now = millis();
        // STM32 continues storing the real clock even during countdown.
        if (now - lastTimeSend >= 1000UL)
        {
            lastTimeSend = now;
            char timeBuffer[16];
            snprintf(timeBuffer, sizeof(timeBuffer), "TIME %02d:%02d",
                     timeinfo.tm_hour, timeinfo.tm_min);
            sendFrame(timeBuffer);
        }

        if (!monitoringActive && targetMinutes >= 0)
        {
            int today = timeinfo.tm_year * 1000 + timeinfo.tm_yday;
            int nowMinutes = timeinfo.tm_hour * 60 + timeinfo.tm_min;
            int reminderMinutes =
                (targetMinutes - REMINDER_MINUTES + 1440) % 1440;

            if (nowMinutes == targetMinutes)
            {
                // Even FALSE at the target time enables future monitoring.
                monitoringActive = true;
                Serial.println("MONITORING MODE - ON until reset or schedule change");
                if (!phoneInUse && !alarmActive)
                    sendFrame("0");
            }
            else if (nowMinutes == reminderMinutes &&
                     lastReminderDate != today)
            {
                lastReminderDate = today;
                sendFrame("2");
                Serial.println("REMINDER MODE");
            }
        }
    }

    // Once monitoring is enabled, no further clock condition is needed.
    // This also continues if a subsequent NTP read fails.
    if (demoRound && !alarmActive) demoRound = false;
    if (demoRound)
    {
        if (millis() - alarmStart >= COUNTDOWN_MS) {
            demoRound = false;
            stopAlarm();
        }
    }
    else if (!alarmActive && available && awake && demoDecision && lastEvent != usedDemoEvent)
    {
        usedDemoEvent = lastEvent;
        demoRound = true;
        Serial.println("DEMO TRUE - one test countdown");
        startAlarmRound();
    }
    else if (monitoringActive)
    {
        if (alarmActive)
        {
            if (millis() - alarmStart >= COUNTDOWN_MS)
            {
                // The latest phone status is used ONLY at round end.
                if (phoneInUse)
                    startAlarmRound();
                else
                    stopAlarm();
            }
        }
        else if (phoneInUse)
        {
            // FALSE -> TRUE after returning to the smile screen.
            startAlarmRound();
        }
    }
    delay(20);
}
