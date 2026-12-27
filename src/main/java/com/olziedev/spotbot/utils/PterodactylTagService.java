package com.olziedev.spotbot.utils;

import com.google.gson.JsonObject;
import com.olziedev.spotbot.SpotBot;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Handles adding and updating custom tags directly in PerchTags/categories/custom.yml on the Minecraft server
 * via the Bloom.host (Pterodactyl) Client API, granting LuckPerms permissions, and reloading PerchTags.
 * Tracks which specific display key (display, display1, display2, ...) belongs to each ticket channel in SQLite
 * so players with multiple custom tags only edit the tag belonging to the current ticket.
 */
public final class PterodactylTagService {

    public static final String BUTTON_PREFIX = "spotbot_add_tag:";
    public static final String BUTTON_SET_IGN_PREFIX = "spotbot_set_tag_ign:";
    public static final String BUTTON_FORCE_PREFIX = "spotbot_force_tag:";
    private static final String[] CUSTOM_TAGS_PATHS = {
            "/plugins/EvergreenTags/categories/custom.yml",
            "/plugins/PerchTags/categories/custom.yml"
    };
    private static final String[] VOUCHER_RESULT_PATHS = {
            "/plugins/EvergreenTags/voucher_result.txt",
            "/plugins/PerchTags/voucher_result.txt"
    };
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
        long cutoff = System.currentTimeMillis() - 86_400_000L;
        PENDING.entrySet().removeIf(e -> e.getValue().createdAt < cutoff);

        String id = UUID.randomUUID().toString().substring(0, 12);
        PENDING.put(id, new PendingTag(rawTag, ign, channelId, System.currentTimeMillis()));
        return id;
    }

    public static PendingTag getPending(String id) {
        return PENDING.get(id);
    }

    public static void updatePendingIgn(String id, String newIgn) {
        PendingTag old = PENDING.get(id);
        if (old != null) {
            PENDING.put(id, new PendingTag(old.rawTag, sanitizeIgn(newIgn), old.channelId, old.createdAt));
        }
    }

    public static void removePending(String id) {
        PENDING.remove(id);
    }

    public static TicketTagBinding getTicketTagBinding(long channelId) {
        try {
            Connection con = SpotBot.getDatabaseManager().getConnection();
            try (PreparedStatement ps = con.prepareStatement("SELECT ign, display_key FROM spot_ticket_tags WHERE channel_id = ?")) {
                ps.setLong(1, channelId);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        return new TicketTagBinding(channelId, rs.getString("ign"), rs.getString("display_key"));
                    }
                }
            }
        } catch (Exception ex) {
            ex.printStackTrace();
        }
        return null;
    }

    public static void saveTicketTagBinding(long channelId, String ign, String displayKey) {
        try {
            Connection con = SpotBot.getDatabaseManager().getConnection();
            try (PreparedStatement ps = con.prepareStatement(
                    "INSERT INTO spot_ticket_tags(channel_id, ign, display_key) VALUES(?, ?, ?) " +
                            "ON CONFLICT(channel_id) DO UPDATE SET ign = excluded.ign, display_key = excluded.display_key")) {
                ps.setLong(1, channelId);
                ps.setString(2, ign);
                ps.setString(3, displayKey);
                ps.executeUpdate();
            }
        } catch (Exception ex) {
            ex.printStackTrace();
        }
    }

    /**
     * Adds a new custom tag for this ticket (verifying & consuming a Custom Tag Voucher first unless requireVoucher=false),
     * OR updates the exact displayKey already created by this ticket without consuming another voucher.
     */
    public static AddResult upsertCustomTag(long channelId, String requestedIgn, String rawTag, boolean requireVoucher) throws Exception {
        String baseUrl = Configuration.getConfig().getString("settings.pterodactyl.url");
        if (baseUrl == null || baseUrl.trim().isEmpty()) {
            baseUrl = "https://mc.bloom.host/api/client";
        }
        baseUrl = baseUrl.replaceAll("/+$", "");
        String serverId = Configuration.getConfig().getString("settings.pterodactyl.server-id").trim();
        String apiKey = Configuration.getConfig().getString("settings.pterodactyl.api-key").trim();

        TicketTagBinding existingBinding = getTicketTagBinding(channelId);
        String cleanIgn = sanitizeIgn(requestedIgn);
        if (cleanIgn.isEmpty() && existingBinding != null) {
            cleanIgn = existingBinding.ign;
        }
        if (cleanIgn.isEmpty()) {
            throw new IllegalArgumentException("Could not determine a valid Minecraft IGN. Use 'Set IGN' first.");
        }

        // If this ticket already created a specific displayKey for this player, update ONLY that key in-place (no new voucher)!
        String targetDisplayKey = (existingBinding != null && existingBinding.ign.equalsIgnoreCase(cleanIgn))
                ? existingBinding.displayKey
                : null;

        // For brand-new tags, verify and consume a Custom Tag Voucher via PerchTags (online + offline OpenInv) first!
        if (targetDisplayKey == null && requireVoucher) {
            VoucherCheckResult check = verifyAndConsumeVoucher(baseUrl, serverId, apiKey, cleanIgn);
            if (!check.success) {
                throw new VoucherMissingException(check.detail);
            }
        }

        String cleanTag = rawTag.replace("\r", "").replace("\n", " ").trim();
        String yamlTag = cleanTag.replace("\\", "\\\\").replace("\"", "\\\"");

        String resolvedCustomTagsPath = null;
        String existingYaml = null;
        Exception lastReadErr = null;
        for (String candidatePath : CUSTOM_TAGS_PATHS) {
            try {
                String encoded = URLEncoder.encode(candidatePath, "UTF-8");
                existingYaml = httpRequest(baseUrl + "/servers/" + serverId + "/files/contents?file=" + encoded,
                        "GET", apiKey, null, null);
                resolvedCustomTagsPath = candidatePath;
                break;
            } catch (Exception ex) {
                lastReadErr = ex;
            }
        }
        if (existingYaml == null || resolvedCustomTagsPath == null) {
            throw lastReadErr != null ? lastReadErr : new RuntimeException("Could not find custom.yml in EvergreenTags or PerchTags.");
        }

        InsertResult result = upsertInCustomYml(existingYaml, cleanIgn, targetDisplayKey, yamlTag);

        String encodedFile = URLEncoder.encode(resolvedCustomTagsPath, "UTF-8");
        httpRequest(baseUrl + "/servers/" + serverId + "/files/write?file=" + encodedFile,
                "POST", apiKey, "text/plain; charset=utf-8", result.updatedYaml);

        // Save/update binding so future edits in this ticket modify this exact slot
        saveTicketTagBinding(channelId, result.resolvedIgn, result.displayKey);

        // Grant LuckPerms permission and reload PerchTags internally
        sendConsoleCommand(baseUrl, serverId, apiKey, "lp user " + result.resolvedIgn + " permission set custom." + result.resolvedIgn);
        sendConsoleCommand(baseUrl, serverId, apiKey, "tags reload");

        return new AddResult(result.resolvedIgn, "custom." + result.resolvedIgn, result.displayKey, result.wasUpdate);
    }

    private static VoucherCheckResult verifyAndConsumeVoucher(String baseUrl, String serverId, String apiKey, String ign) throws Exception {
        String reqId = UUID.randomUUID().toString().substring(0, 10);
        sendConsoleCommand(baseUrl, serverId, apiKey, "tags takevoucher " + ign + " " + reqId);

        for (int attempt = 0; attempt < 12; attempt++) {
            Thread.sleep(400);
            for (String candidatePath : VOUCHER_RESULT_PATHS) {
                try {
                    String encodedResult = URLEncoder.encode(candidatePath, "UTF-8");
                    String url = baseUrl + "/servers/" + serverId + "/files/contents?file=" + encodedResult;
                    String text = httpRequest(url, "GET", apiKey, null, null).trim();
                    if (text.startsWith(reqId + ":")) {
                        String rest = text.substring(reqId.length() + 1);
                        int sep = rest.indexOf(':');
                        String status = sep >= 0 ? rest.substring(0, sep) : rest;
                        String detail = sep >= 0 ? rest.substring(sep + 1) : "";
                        return new VoucherCheckResult("OK".equalsIgnoreCase(status), detail);
                    }
                } catch (Exception ignored) {
                    // File may not exist yet on first poll or plugin folder not migrated yet
                }
            }
        }
        return new VoucherCheckResult(false, "Timed out verifying Custom Tag Voucher for " + ign + " on the server.");
    }

    public static final class VoucherMissingException extends RuntimeException {
        public VoucherMissingException(String message) {
            super(message);
        }
    }

    private static final class VoucherCheckResult {
        final boolean success;
        final String detail;

        VoucherCheckResult(boolean success, String detail) {
            this.success = success;
            this.detail = detail;
        }
    }

    private static InsertResult upsertInCustomYml(String yaml, String ign, String targetDisplayKey, String escapedTag) {
        String[] rawLines = yaml.replace("\r\n", "\n").replace("\r", "\n").split("\n", -1);
        List<String> lines = new ArrayList<>();
        for (String l : rawLines) {
            lines.add(l);
        }

        Pattern entryPattern = Pattern.compile("^  ([^\\s:#][^:]*):\\s*$");
        Pattern displayKeyPattern = Pattern.compile("^    (display(\\d*))\\s*:");

        int playerHeaderIdx = -1;
        String resolvedIgn = ign;
        for (int i = 0; i < lines.size(); i++) {
            Matcher m = entryPattern.matcher(lines.get(i));
            if (m.matches() && m.group(1).trim().equalsIgnoreCase(ign)) {
                playerHeaderIdx = i;
                resolvedIgn = m.group(1).trim();
                break;
            }
        }

        if (playerHeaderIdx == -1) {
            String keyToUse = (targetDisplayKey != null && !targetDisplayKey.isEmpty()) ? targetDisplayKey : "display";
            StringBuilder sb = new StringBuilder(yaml.replaceAll("\\s+$", ""));
            sb.append("\n\n  ").append(ign).append(":\n");
            sb.append("    ").append(keyToUse).append(": \"").append(escapedTag).append("\"\n");
            return new InsertResult(sb.toString(), ign, keyToUse, false);
        }

        int sectionEnd = playerHeaderIdx + 1;
        boolean hasBaseDisplay = false;
        int maxDisplayNum = 0;
        int targetLineIdx = -1;

        while (sectionEnd < lines.size()) {
            String line = lines.get(sectionEnd);
            if (!line.trim().isEmpty() && !line.startsWith("    ")) {
                break;
            }
            Matcher dm = displayKeyPattern.matcher(line);
            if (dm.find()) {
                String fullKey = dm.group(1);
                String numStr = dm.group(2);
                if (targetDisplayKey != null && fullKey.equalsIgnoreCase(targetDisplayKey)) {
                    targetLineIdx = sectionEnd;
                }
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

        boolean wasUpdate = false;
        String finalKey;
        if (targetLineIdx != -1) {
            // Update the exact existing display key belonging to this ticket!
            lines.set(targetLineIdx, "    " + targetDisplayKey + ": \"" + escapedTag + "\"");
            finalKey = targetDisplayKey;
            wasUpdate = true;
        } else {
            finalKey = !hasBaseDisplay ? "display" : ("display" + (maxDisplayNum + 1));
            int insertAt = sectionEnd;
            while (insertAt > playerHeaderIdx + 1 && lines.get(insertAt - 1).trim().isEmpty()) {
                insertAt--;
            }
            lines.add(insertAt, "    " + finalKey + ": \"" + escapedTag + "\"");
        }

        StringBuilder out = new StringBuilder();
        for (int i = 0; i < lines.size(); i++) {
            out.append(lines.get(i));
            if (i < lines.size() - 1) out.append('\n');
        }
        return new InsertResult(out.toString(), resolvedIgn, finalKey, wasUpdate);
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

    public static String sanitizeIgn(String raw) {
        if (raw == null) return "";
        String trimmed = raw.trim();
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

    public static final class TicketTagBinding {
        public final long channelId;
        public final String ign;
        public final String displayKey;

        TicketTagBinding(long channelId, String ign, String displayKey) {
            this.channelId = channelId;
            this.ign = ign;
            this.displayKey = displayKey;
        }
    }

    private static final class InsertResult {
        final String updatedYaml;
        final String resolvedIgn;
        final String displayKey;
        final boolean wasUpdate;

        InsertResult(String updatedYaml, String resolvedIgn, String displayKey, boolean wasUpdate) {
            this.updatedYaml = updatedYaml;
            this.resolvedIgn = resolvedIgn;
            this.displayKey = displayKey;
            this.wasUpdate = wasUpdate;
        }
    }

    public static final class AddResult {
        public final String ign;
        public final String permission;
        public final String displayKey;
        public final boolean wasUpdate;

        AddResult(String ign, String permission, String displayKey, boolean wasUpdate) {
            this.ign = ign;
            this.permission = permission;
            this.displayKey = displayKey;
            this.wasUpdate = wasUpdate;
        }
    }
}
