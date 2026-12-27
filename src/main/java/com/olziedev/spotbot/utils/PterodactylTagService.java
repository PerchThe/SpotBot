package com.olziedev.spotbot.utils;

import com.google.gson.JsonObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Handles adding custom tags directly to PerchTags/categories/custom.yml on the Minecraft server
 * via the Bloom.host (Pterodactyl) Client API, granting the LuckPerms permission, and reloading PerchTags.
 */
public final class PterodactylTagService {

    public static final String BUTTON_PREFIX = "spotbot_add_tag:";
    private static final String CUSTOM_TAGS_PATH = "/plugins/PerchTags/categories/custom.yml";
    private static final Map<String, PendingTag> PENDING = new ConcurrentHashMap<>();

    private PterodactylTagService() {
    }

    public static boolean isConfigured() {
        String apiKey = Configuration.getConfig().getString("settings.pterodactyl.api-key");
        String serverId = Configuration.getConfig().getString("settings.pterodactyl.server-id");
        return apiKey != null && !apiKey.trim().isEmpty()
                && serverId != null && !serverId.trim().isEmpty();
    }

    public static String registerPending(String rawTag, String ign, long channelId) {
        // Evict stale entries older than 24h to keep memory bounded
        long cutoff = System.currentTimeMillis() - 86_400_000L;
        PENDING.entrySet().removeIf(e -> e.getValue().createdAt < cutoff);

        String id = UUID.randomUUID().toString().substring(0, 12);
        PENDING.put(id, new PendingTag(rawTag, ign, channelId, System.currentTimeMillis()));
        return id;
    }

    public static PendingTag getPending(String id) {
        return PENDING.get(id);
    }

    public static void removePending(String id) {
        PENDING.remove(id);
    }

    public static AddResult addCustomTag(String ign, String rawTag) throws Exception {
        String baseUrl = Configuration.getConfig().getString("settings.pterodactyl.url");
        if (baseUrl == null || baseUrl.trim().isEmpty()) {
            baseUrl = "https://mc.bloom.host/api/client";
        }
        baseUrl = baseUrl.replaceAll("/+$", "");
        String serverId = Configuration.getConfig().getString("settings.pterodactyl.server-id").trim();
        String apiKey = Configuration.getConfig().getString("settings.pterodactyl.api-key").trim();

        String cleanIgn = sanitizeIgn(ign);
        if (cleanIgn.isEmpty()) {
            throw new IllegalArgumentException("Could not determine a valid Minecraft IGN.");
        }
        String cleanTag = rawTag.replace("\r", "").replace("\n", " ").trim();
        String yamlTag = cleanTag.replace("\\", "\\\\").replace("\"", "\\\"");

        String encodedFile = URLEncoder.encode(CUSTOM_TAGS_PATH, "UTF-8");
        String existing = httpRequest(baseUrl + "/servers/" + serverId + "/files/contents?file=" + encodedFile,
                "GET", apiKey, null, null);

        InsertResult inserted = insertIntoCustomYml(existing, cleanIgn, yamlTag);

        httpRequest(baseUrl + "/servers/" + serverId + "/files/write?file=" + encodedFile,
                "POST", apiKey, "text/plain; charset=utf-8", inserted.updatedYaml);

        // Grant LuckPerms permission and reload PerchTags
        sendConsoleCommand(baseUrl, serverId, apiKey, "lp user " + cleanIgn + " permission set custom." + cleanIgn);
        sendConsoleCommand(baseUrl, serverId, apiKey, "plugman reload PerchTags");

        return new AddResult(cleanIgn, "custom." + cleanIgn, inserted.displayKey);
    }

    private static InsertResult insertIntoCustomYml(String yaml, String ign, String escapedTag) {
        String[] rawLines = yaml.replace("\r\n", "\n").replace("\r", "\n").split("\n", -1);
        List<String> lines = new ArrayList<>();
        for (String l : rawLines) {
            lines.add(l);
        }

        // Look for an existing "  <ign>:" entry (case-insensitive)
        Pattern entryPattern = Pattern.compile("^  ([^\\s:#][^:]*):\\s*$");
        Pattern displayKeyPattern = Pattern.compile("^    (display(\\d*))\\s*:");

        int playerHeaderIdx = -1;
        for (int i = 0; i < lines.size(); i++) {
            Matcher m = entryPattern.matcher(lines.get(i));
            if (m.matches() && m.group(1).trim().equalsIgnoreCase(ign)) {
                playerHeaderIdx = i;
                break;
            }
        }

        if (playerHeaderIdx == -1) {
            // Append brand new player section at the end
            StringBuilder sb = new StringBuilder(yaml.replaceAll("\\s+$", ""));
            sb.append("\n\n  ").append(ign).append(":\n");
            sb.append("    display: \"").append(escapedTag).append("\"\n");
            return new InsertResult(sb.toString(), "display");
        }

        // Find the end of this player's section and the highest displayN key
        int sectionEnd = playerHeaderIdx + 1;
        boolean hasBaseDisplay = false;
        int maxDisplayNum = 0;

        while (sectionEnd < lines.size()) {
            String line = lines.get(sectionEnd);
            if (!line.trim().isEmpty() && !line.startsWith("    ")) {
                break;
            }
            Matcher dm = displayKeyPattern.matcher(line);
            if (dm.find()) {
                String numStr = dm.group(2);
                if (numStr == null || numStr.isEmpty()) {
                    hasBaseDisplay = true;
                } else {
                    try {
                        int n = Integer.parseInt(numStr);
                        if (n > maxDisplayNum) maxDisplayNum = n;
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
            sectionEnd++;
        }

        String nextKey = !hasBaseDisplay ? "display" : ("display" + (maxDisplayNum + 1));

        // Insert right after the last non-blank line in this player's section
        int insertAt = sectionEnd;
        while (insertAt > playerHeaderIdx + 1 && lines.get(insertAt - 1).trim().isEmpty()) {
            insertAt--;
        }
        lines.add(insertAt, "    " + nextKey + ": \"" + escapedTag + "\"");

        StringBuilder out = new StringBuilder();
        for (int i = 0; i < lines.size(); i++) {
            out.append(lines.get(i));
            if (i < lines.size() - 1) out.append('\n');
        }
        return new InsertResult(out.toString(), nextKey);
    }

    private static void sendConsoleCommand(String baseUrl, String serverId, String apiKey, String command) throws Exception {
        JsonObject payload = new JsonObject();
        payload.addProperty("command", command);
        httpRequest(baseUrl + "/servers/" + serverId + "/command",
                "POST", apiKey, "application/json", payload.toString());
    }

    private static String httpRequest(String urlStr, String method, String apiKey, String contentType, String body) throws Exception {
        URL url = new URL(urlStr);
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        conn.setRequestMethod(method);
        conn.setConnectTimeout(10000);
        conn.setReadTimeout(15000);
        conn.setRequestProperty("Authorization", "Bearer " + apiKey);
        conn.setRequestProperty("Accept", "application/json");
        if (contentType != null) {
            conn.setRequestProperty("Content-Type", contentType);
        }
        if (body != null) {
            conn.setDoOutput(true);
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            try (OutputStream os = conn.getOutputStream()) {
                os.write(bytes);
            }
        }
        int code = conn.getResponseCode();
        InputStream stream = (code >= 200 && code < 300) ? conn.getInputStream() : conn.getErrorStream();
        String respText = "";
        if (stream != null) {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = stream.read(buf)) != -1) {
                baos.write(buf, 0, n);
            }
            stream.close();
            respText = new String(baos.toByteArray(), StandardCharsets.UTF_8);
        }
        if (code < 200 || code >= 300) {
            throw new RuntimeException("Pterodactyl API HTTP " + code + ": " + respText);
        }
        return respText;
    }

    private static String sanitizeIgn(String raw) {
        if (raw == null) return "";
        String trimmed = raw.trim();
        // Strip leading/trailing punctuation or spaces, keep valid MC username characters
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_' || c == '.') {
                sb.append(c);
            } else if (sb.length() > 0) {
                break;
            }
        }
        return sb.toString();
    }

    public static final class PendingTag {
        public final String rawTag;
        public final String ign;
        public final long channelId;
        public final long createdAt;

        PendingTag(String rawTag, String ign, long channelId, long createdAt) {
            this.rawTag = rawTag;
            this.ign = ign;
            this.channelId = channelId;
            this.createdAt = createdAt;
        }
    }

    private static final class InsertResult {
        final String updatedYaml;
        final String displayKey;

        InsertResult(String updatedYaml, String displayKey) {
            this.updatedYaml = updatedYaml;
            this.displayKey = displayKey;
        }
    }

    public static final class AddResult {
        public final String ign;
        public final String permission;
        public final String displayKey;

        AddResult(String ign, String permission, String displayKey) {
            this.ign = ign;
            this.permission = permission;
            this.displayKey = displayKey;
        }
    }
}
