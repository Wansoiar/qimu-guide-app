package com.qimu.guide.service;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** Immutable identity of one read-only status request. No phone number or RTC token. */
final class IdleTourCheck {
    final String sessionId;
    final String deviceId;
    final String glassesId;
    private final Object activeTour;
    private final long startedAt;

    IdleTourCheck(String sessionId, Object activeTour, String deviceId, String glassesId, long now) {
        this.sessionId = sessionId;
        this.activeTour = activeTour;
        this.deviceId = deviceId;
        this.glassesId = glassesId;
        startedAt = now;
    }

    boolean confirmed(int status, String body) {
        if (status != 200 || body == null) return false;
        try {
            JsonObject envelope = JsonParser.parseString(body).getAsJsonObject();
            JsonElement code = envelope.get("code");
            if (code == null || !code.isJsonPrimitive() || !code.getAsJsonPrimitive().isNumber()
                    || !"0".equals(code.getAsString())) return false;
            JsonObject data = envelope.getAsJsonObject("data");
            if (data == null) return false;
            JsonElement id = data.get("session_id");
            JsonElement ended = data.get("idle_ended");
            return id != null && id.isJsonPrimitive() && id.getAsJsonPrimitive().isString()
                    && sessionId.equals(id.getAsString()) && ended != null && ended.isJsonPrimitive()
                    && ended.getAsJsonPrimitive().isBoolean() && ended.getAsBoolean();
        } catch (RuntimeException malformed) {
            return false;
        }
    }

    boolean stillCurrent(String id, Object current, String device, String glasses, long now) {
        return now >= startedAt && now - startedAt <= 10_000L
                && current == activeTour && sessionId.equals(id)
                && deviceId.equals(device) && glassesId.equals(glasses);
    }

    static boolean matchesGlasses(String expected, String address) {
        return expected != null && !expected.isEmpty() && expected.equalsIgnoreCase(address);
    }
}
