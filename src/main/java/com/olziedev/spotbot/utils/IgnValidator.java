package com.olziedev.spotbot.utils;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

/**
 * Validates Minecraft in-game names (Java via Mojang API + Bedrock '.' prefix format).
 * Gracefully falls back to format-only validation if Mojang's API is unreachable.
 */
public final class IgnValidator {

    private static final Pattern JAVA_IGN = Pattern.compile("^[A-Za-z0-9_]{3,16}$");
    private static final Pattern BEDROCK_IGN = Pattern.compile("^\\.[A-Za-z0-9_]{3,16}$");

    private IgnValidator() {
    }

    public static ValidationResult validate(String rawInput) {
        if (rawInput == null) {
            return ValidationResult.invalid("Please enter your Minecraft in-game name.");
        }
        String trimmed = rawInput.trim();
        if (trimmed.isEmpty()) {
            return ValidationResult.invalid("Please enter your Minecraft in-game name.");
        }

        // Allow Bedrock/Floodgate names prefixed with '.' (cannot be verified against Mojang API)
        if (BEDROCK_IGN.matcher(trimmed).matches()) {
            return ValidationResult.valid(trimmed);
        }

        if (!JAVA_IGN.matcher(trimmed).matches()) {
            return ValidationResult.invalid(
                    "`" + sanitizeDisplay(trimmed) + "` is not a valid Minecraft username. "
                            + "Usernames must be 3–16 characters (letters, numbers, and underscores only — or start with `.` for Bedrock)."
            );
        }

        // Verify Java username exists via Mojang API and normalize capitalization
        try {
            String encoded = URLEncoder.encode(trimmed, "UTF-8");
            URL url = new URL("https://api.mojang.com/users/profiles/minecraft/" + encoded);
            HttpURLConnection conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(4000);
            conn.setReadTimeout(4000);
            conn.setRequestProperty("User-Agent", "SpotBot-IgnValidator");

            int code = conn.getResponseCode();
            if (code == 200) {
                try (InputStream is = conn.getInputStream()) {
                    ByteArrayOutputStream baos = new ByteArrayOutputStream();
                    byte[] buf = new byte[1024];
                    int n;
                    while ((n = is.read(buf)) != -1) {
                        baos.write(buf, 0, n);
                    }
                    String body = new String(baos.toByteArray(), StandardCharsets.UTF_8);
                    JsonObject obj = new JsonParser().parse(body).getAsJsonObject();
                    if (obj.has("name") && !obj.get("name").isJsonNull()) {
                        return ValidationResult.valid(obj.get("name").getAsString());
                    }
                    return ValidationResult.valid(trimmed);
                }
            } else if (code == 404 || code == 204) {
                return ValidationResult.invalid(
                        "Couldn't find a Minecraft account named `" + trimmed + "`. "
                                + "Please double-check your spelling and enter your exact in-game name!"
                );
            }
            // Any other status (429 rate-limit, 5xx Mojang outage): fall back to format-valid
            return ValidationResult.valid(trimmed);
        } catch (Exception ignored) {
            // Network/timeout fallback: accept regex-valid username so tickets never get stuck
            return ValidationResult.valid(trimmed);
        }
    }

    private static String sanitizeDisplay(String s) {
        String clean = s.replace("`", "'").replace("\n", " ").trim();
        return clean.length() > 32 ? clean.substring(0, 32) + "..." : clean;
    }

    public static final class ValidationResult {
        public final boolean valid;
        public final String canonicalName;
        public final String errorMessage;

        private ValidationResult(boolean valid, String canonicalName, String errorMessage) {
            this.valid = valid;
            this.canonicalName = canonicalName;
            this.errorMessage = errorMessage;
        }

        static ValidationResult valid(String canonicalName) {
            return new ValidationResult(true, canonicalName, null);
        }

        static ValidationResult invalid(String errorMessage) {
            return new ValidationResult(false, null, errorMessage);
        }
    }
}
