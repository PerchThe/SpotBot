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
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Handles adding and updating custom tags directly in EvergreenTags/PerchTags categories/custom.yml on the Minecraft server
 * via the Bloom.host (Pterodactyl) Client API, granting LuckPerms permissions, and reloading tags.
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
    private static final String[] PLUGIN_DATA_DIRS = {
            "/plugins/EvergreenTags",
            "/plugins/PerchTags"
    };
    private static final Map<String, PendingTag> PENDING = new ConcurrentHashMap<>();
    private static final Set<Long> IN_FLIGHT_CHANNELS = ConcurrentHashMap.newKeySet();
    private static final Set<String> IN_FLIGHT_PLAYERS = ConcurrentHashMap.newKeySet();
    private static final int MAX_TAG_LENGTH = 512;
    private static final Pattern CONTROL_AND_YAML_LINEBREAKS = Pattern.compile("[\\u0000-\\u001F\\u007F\\u0085\\u2028\\u2029]+");
    private static final Pattern SAFE_SERVER_ID = Pattern.compile("^[A-Za-z0-9_-]{4,64}$");
    private static final ReentrantLock GLOBAL_TAG_LOCK = new ReentrantLock(true);

    private PterodactylTagService() {
    }

    public static boolean isConfigured() {
        String apiKey = Configuration.getConfig().getString("settings.pterodactyl.api-key");
        String serverId = Configuration.getConfig().getString("settings.pterodactyl.server-id");
        return apiKey != null && !apiKey.trim().isEmpty()
                && serverId != null && !serverId.trim().isEmpty();
    }

    public static boolean isOperationInProgress(long channelId, String ign) {
        if (IN_FLIGHT_CHANNELS.contains(channelId)) return true;
        String key = normalizeLockKey(ign);
        return !key.isEmpty() && IN_FLIGHT_PLAYERS.contains(key);
    }

    private static String normalizeLockKey(String ign) {
        String clean = sanitizeIgn(ign);
        return clean.toLowerCase(Locale.ROOT);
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
            return SpotBot.getDatabaseManager().query(con -> {
                try (PreparedStatement ps = con.prepareStatement("SELECT ign, display_key FROM spot_ticket_tags WHERE channel_id = ?")) {
                    ps.setLong(1, channelId);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            return new TicketTagBinding(channelId, rs.getString("ign"), rs.getString("display_key"));
                        }
                    }
                }
                return null;
            });
        } catch (Exception ex) {
            ex.printStackTrace();
        }
        return null;
    }

    public static void saveTicketTagBinding(long channelId, String ign, String displayKey) {
        try {
            SpotBot.getDatabaseManager().execute(con -> {
                try (PreparedStatement ps = con.prepareStatement(
                        "INSERT INTO spot_ticket_tags(channel_id, ign, display_key) VALUES(?, ?, ?) " +
                                "ON CONFLICT(channel_id) DO UPDATE SET ign = excluded.ign, display_key = excluded.display_key")) {
                    ps.setLong(1, channelId);
                    ps.setString(2, ign);
                    ps.setString(3, displayKey);
                    ps.executeUpdate();
                }
            });
        } catch (Exception ex) {
            ex.printStackTrace();
        }
    }

    /**
     * Atomically adds or updates a custom tag for this ticket:
     * 1. Acquires per-ticket & per-player locks (preventing double-click / concurrent double-consumption)
     *    and a global lock serializing custom.yml read-modify-write and voucher checks.
     * 2. Reads & validates custom.yml FIRST (confirming API connectivity & valid 'tags:' YAML structure).
     * 3. Inserts the player entry cleanly INSIDE the 'tags:' YAML section and writes custom.yml BEFORE touching any voucher.
     * 4. Only AFTER custom.yml write succeeds, consumes the Custom Tag Voucher (rolling back custom.yml if missing/failed).
     * 5. Saves the ticket binding, grants the LuckPerms permission, and reloads tags.
     */
    public static AddResult upsertCustomTag(long channelId, String requestedIgn, String rawTag, boolean requireVoucher) throws Exception {
        String baseUrl = Configuration.getConfig().getString("settings.pterodactyl.url");
        if (baseUrl == null || baseUrl.trim().isEmpty()) {
            baseUrl = "https://mc.bloom.host/api/client";
        }
        baseUrl = baseUrl.replaceAll("/+$", "");
        String serverId = Configuration.getConfig().getString("settings.pterodactyl.server-id").trim();
        String apiKey = Configuration.getConfig().getString("settings.pterodactyl.api-key").trim();
        if (!SAFE_SERVER_ID.matcher(serverId).matches()) {
            throw new IllegalStateException("Invalid settings.pterodactyl.server-id configured.");
        }
        String lowerBase = baseUrl.toLowerCase(Locale.ROOT);
        if (!lowerBase.startsWith("https://") && !lowerBase.startsWith("http://localhost") && !lowerBase.startsWith("http://127.0.0.1")) {
            throw new IllegalStateException("Refusing insecure non-HTTPS Pterodactyl API URL.");
        }

        TicketTagBinding preBinding = getTicketTagBinding(channelId);
        String cleanIgn = sanitizeIgn(requestedIgn);
        if (cleanIgn.isEmpty() && preBinding != null) {
            cleanIgn = preBinding.ign;
        }
        if (cleanIgn.isEmpty()) {
            throw new IllegalArgumentException("Could not determine a valid Minecraft IGN. Use 'Set IGN' first.");
        }

        String playerLockKey = cleanIgn.toLowerCase(Locale.ROOT);
        if (!IN_FLIGHT_CHANNELS.add(channelId)) {
            throw new OperationInProgressException("A tag operation is already in progress for this ticket. Please wait for it to finish.");
        }
        if (!IN_FLIGHT_PLAYERS.add(playerLockKey)) {
            IN_FLIGHT_CHANNELS.remove(channelId);
            throw new OperationInProgressException("A tag operation is already in progress for **" + cleanIgn + "**. Please wait for it to finish.");
        }

        try {
            GLOBAL_TAG_LOCK.lock();
            try {
                // Re-read binding under lock in case a previous operation just finished.
                TicketTagBinding existingBinding = getTicketTagBinding(channelId);
                String targetDisplayKey = (existingBinding != null && existingBinding.ign.equalsIgnoreCase(cleanIgn))
                        ? existingBinding.displayKey
                        : null;

                String cleanTag = sanitizeForYamlValue(MinecraftTagRenderer.sanitizeTagString(rawTag));
                if (cleanTag.isEmpty()) {
                    throw new IllegalArgumentException("The tag is empty after sanitization.");
                }
                if (cleanTag.length() > MAX_TAG_LENGTH) {
                    throw new IllegalArgumentException("Tag exceeds the maximum allowed length (" + MAX_TAG_LENGTH + " characters).");
                }
                String yamlTag = cleanTag.replace("\\", "\\\\").replace("\"", "\\\"");

                // 1. Read & validate custom.yml FIRST (before touching any voucher!)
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
                    throw new RuntimeException(
                            "Could not read custom.yml from server (no voucher was touched): "
                                    + (lastReadErr != null ? lastReadErr.getMessage() : "File not found in EvergreenTags or PerchTags"),
                            lastReadErr
                    );
                }

                // 2. Compute and validate updated YAML (inserting cleanly INSIDE the top-level 'tags:' section)
                InsertResult result = upsertInCustomYml(existingYaml, cleanIgn, targetDisplayKey, yamlTag);

                // 3. Write updated custom.yml BEFORE consuming the voucher!
                //    Note: tags reload has NOT been called yet, and GLOBAL_TAG_LOCK prevents any concurrent readers.
                String encodedFile = URLEncoder.encode(resolvedCustomTagsPath, "UTF-8");
                try {
                    httpRequest(baseUrl + "/servers/" + serverId + "/files/write?file=" + encodedFile,
                            "POST", apiKey, "text/plain; charset=utf-8", result.updatedYaml);
                } catch (Exception writeEx) {
                    throw new RuntimeException(
                            "Failed to write custom.yml (no voucher was touched): " + writeEx.getMessage(),
                            writeEx
                    );
                }

                // 4. Only AFTER custom.yml write succeeds, consume the Custom Tag Voucher for brand-new tags.
                //    If voucher check fails or times out, roll back custom.yml immediately so nothing is left dirty!
                if (targetDisplayKey == null && requireVoucher) {
                    VoucherCheckResult check;
                    try {
                        check = verifyAndConsumeVoucher(baseUrl, serverId, apiKey, cleanIgn);
                    } catch (Exception voucherEx) {
                        rollbackCustomYml(baseUrl, serverId, apiKey, encodedFile, existingYaml);
                        throw new RuntimeException(
                                "Failed to verify Custom Tag Voucher (custom.yml was rolled back): " + voucherEx.getMessage(),
                                voucherEx
                        );
                    }
                    if (!check.success) {
                        rollbackCustomYml(baseUrl, serverId, apiKey, encodedFile, existingYaml);
                        if (check.timedOut) {
                            throw new VoucherTimeoutException(check.detail);
                        }
                        throw new VoucherMissingException(check.detail);
                    }
                }

                // 5. Save/update binding so future edits in this ticket modify this exact slot
                saveTicketTagBinding(channelId, result.resolvedIgn, result.displayKey);

                // 6. Grant LuckPerms permission and reload tags
                StringBuilder postWarnings = new StringBuilder();
                try {
                    sendConsoleCommand(baseUrl, serverId, apiKey, "lp user " + result.resolvedIgn + " permission set custom." + result.resolvedIgn);
                } catch (Exception ex) {
                    SpotBot.getLogger().error("LuckPerms command failed for " + result.resolvedIgn + ": " + ex.getMessage());
                    postWarnings.append("LuckPerms permission grant failed (`lp user ").append(result.resolvedIgn)
                            .append(" permission set custom.").append(result.resolvedIgn).append("`)");
                }
                try {
                    sendConsoleCommand(baseUrl, serverId, apiKey, "tags reload");
                } catch (Exception ex) {
                    SpotBot.getLogger().error("Tags reload command failed: " + ex.getMessage());
                    if (postWarnings.length() > 0) postWarnings.append("\n");
                    postWarnings.append("Tags reload failed (`/tags reload`)");
                }

                return new AddResult(
                        result.resolvedIgn,
                        "custom." + result.resolvedIgn,
                        result.displayKey,
                        result.wasUpdate,
                        postWarnings.length() == 0 ? null : postWarnings.toString()
                );
            } finally {
                GLOBAL_TAG_LOCK.unlock();
            }
        } finally {
            IN_FLIGHT_PLAYERS.remove(playerLockKey);
            IN_FLIGHT_CHANNELS.remove(channelId);
        }
    }

    private static void rollbackCustomYml(String baseUrl, String serverId, String apiKey, String encodedFile, String originalYaml) {
        try {
            httpRequest(baseUrl + "/servers/" + serverId + "/files/write?file=" + encodedFile,
                    "POST", apiKey, "text/plain; charset=utf-8", originalYaml);
        } catch (Exception rollbackEx) {
            SpotBot.getLogger().error("CRITICAL: Failed to roll back custom.yml after voucher failure: " + rollbackEx.getMessage());
            rollbackEx.printStackTrace();
        }
    }

    private static VoucherCheckResult verifyAndConsumeVoucher(String baseUrl, String serverId, String apiKey, String ign) throws Exception {
        // Called under GLOBAL_TAG_LOCK so no two voucher checks can ever collide on voucher_result.txt.
        // Also checks per-request unique result files (voucher_result_<reqId>.txt) for forward compatibility.
        String reqId = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        sendConsoleCommand(baseUrl, serverId, apiKey, "tags takevoucher " + ign + " " + reqId);

        List<String> candidatePaths = new ArrayList<>();
        for (String dir : PLUGIN_DATA_DIRS) {
            candidatePaths.add(dir + "/voucher_result_" + reqId + ".txt");
            candidatePaths.add(dir + "/voucher_result.txt");
        }

        // Poll up to 12 seconds (30 * 400ms) so momentary server lag never causes false timeouts.
        for (int attempt = 0; attempt < 30; attempt++) {
            Thread.sleep(400);
            for (String candidatePath : candidatePaths) {
                try {
                    String encodedResult = URLEncoder.encode(candidatePath, "UTF-8");
                    String url = baseUrl + "/servers/" + serverId + "/files/contents?file=" + encodedResult;
                    String text = httpRequest(url, "GET", apiKey, null, null).trim();
                    if (text.startsWith(reqId + ":")) {
                        String rest = text.substring(reqId.length() + 1);
                        int sep = rest.indexOf(':');
                        String status = sep >= 0 ? rest.substring(0, sep) : rest;
                        String detail = sep >= 0 ? rest.substring(sep + 1) : "";
                        return new VoucherCheckResult("OK".equalsIgnoreCase(status), false, detail);
                    }
                } catch (Exception ignored) {
                    // File may not exist yet on first poll or plugin folder not migrated yet
                }
            }
        }
        return new VoucherCheckResult(
                false,
                true,
                "Timed out waiting for the Minecraft server to verify a Custom Tag Voucher for **" + ign + "** (custom.yml was rolled back). Please check if the server is online/lagging and verify in-game before retrying."
        );
    }

    public static final class VoucherMissingException extends RuntimeException {
        public VoucherMissingException(String message) {
            super(message);
        }
    }

    public static final class VoucherTimeoutException extends RuntimeException {
        public VoucherTimeoutException(String message) {
            super(message);
        }
    }

    public static final class OperationInProgressException extends RuntimeException {
        public OperationInProgressException(String message) {
            super(message);
        }
    }

    private static final class VoucherCheckResult {
        final boolean success;
        final boolean timedOut;
        final String detail;

        VoucherCheckResult(boolean success, boolean timedOut, String detail) {
            this.success = success;
            this.timedOut = timedOut;
            this.detail = detail;
        }
    }

    private static InsertResult upsertInCustomYml(String yaml, String ign, String targetDisplayKey, String escapedTag) {
        if (yaml == null || yaml.trim().isEmpty()) {
            throw new IllegalStateException("custom.yml is empty — aborting before touching any voucher.");
        }

        String normalized = yaml.replace("\r\n", "\n").replace("\r", "\n");
        String[] rawLines = normalized.split("\n", -1);
        List<String> lines = new ArrayList<>(rawLines.length + 4);
        for (String l : rawLines) {
            lines.add(l);
        }

        // Locate the top-level 'tags:' section (column 0, optional empty map/list or comment)
        Pattern tagsSectionPattern = Pattern.compile("^tags\\s*:\\s*(\\{\\s*\\}|\\[\\s*\\])?\\s*(#.*)?$");
        int tagsStartIdx = -1;
        for (int i = 0; i < lines.size(); i++) {
            if (tagsSectionPattern.matcher(lines.get(i)).matches()) {
                tagsStartIdx = i;
                break;
            }
        }
        if (tagsStartIdx == -1) {
            throw new IllegalStateException("custom.yml is missing a top-level 'tags:' section — aborting before touching any voucher.");
        }

        // Normalize inline empty `tags: {}` or `tags: []` to `tags:` so child entries parse cleanly
        if (lines.get(tagsStartIdx).matches("^tags\\s*:\\s*(\\{\\s*\\}|\\[\\s*\\])\\s*(#.*)?$")) {
            lines.set(tagsStartIdx, "tags:");
        }

        // Determine the exclusive end index of the `tags:` section (next top-level non-comment line or EOF)
        int tagsEndIdx = lines.size();
        for (int i = tagsStartIdx + 1; i < lines.size(); i++) {
            String line = lines.get(i);
            if (line.isEmpty()) continue;
            char first = line.charAt(0);
            if (!Character.isWhitespace(first) && first != '#') {
                tagsEndIdx = i;
                break;
            }
        }

        Pattern entryPattern = Pattern.compile("^  ([^\\s:#][^:]*):\\s*(#.*)?$");
        Pattern displayKeyPattern = Pattern.compile("^    (display(\\d*))\\s*:");

        // Search ONLY within the 'tags:' section [tagsStartIdx + 1, tagsEndIdx)
        int playerHeaderIdx = -1;
        String resolvedIgn = ign;
        for (int i = tagsStartIdx + 1; i < tagsEndIdx; i++) {
            Matcher m = entryPattern.matcher(lines.get(i));
            if (m.matches() && m.group(1).trim().equalsIgnoreCase(ign)) {
                playerHeaderIdx = i;
                resolvedIgn = m.group(1).trim();
                break;
            }
        }

        if (playerHeaderIdx == -1) {
            String keyToUse = (targetDisplayKey != null && !targetDisplayKey.isEmpty()) ? targetDisplayKey : "display";
            int insertAt = tagsEndIdx;
            // Walk back past trailing blank lines inside `tags:` so new entries stay cleanly inside `tags:`
            while (insertAt > tagsStartIdx + 1 && lines.get(insertAt - 1).trim().isEmpty()) {
                insertAt--;
            }

            List<String> block = new ArrayList<>();
            if (insertAt > tagsStartIdx + 1) {
                block.add("");
            }
            block.add("  " + ign + ":");
            block.add("    " + keyToUse + ": \"" + escapedTag + "\"");
            lines.addAll(insertAt, block);

            return new InsertResult(joinLines(lines), ign, keyToUse, false);
        }

        int sectionEnd = playerHeaderIdx + 1;
        boolean hasBaseDisplay = false;
        int maxDisplayNum = 0;
        int targetLineIdx = -1;

        while (sectionEnd < tagsEndIdx) {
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

        return new InsertResult(joinLines(lines), resolvedIgn, finalKey, wasUpdate);
    }

    private static String joinLines(List<String> lines) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < lines.size(); i++) {
            out.append(lines.get(i));
            if (i < lines.size() - 1) out.append('\n');
        }
        String result = out.toString();
        if (!result.endsWith("\n")) {
            result += "\n";
        }
        return result;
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

    private static String sanitizeForYamlValue(String raw) {
        if (raw == null) return "";
        return CONTROL_AND_YAML_LINEBREAKS.matcher(raw).replaceAll(" ").trim();
    }

    public static String sanitizeIgn(String raw) {
        if (raw == null) return "";
        String trimmed = raw.trim();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_') {
                sb.append(c);
            } else if (sb.length() > 0) {
                break;
            }
        }
        String candidate = sb.toString();
        if (candidate.length() < 3 || candidate.length() > 16) {
            return "";
        }
        return candidate;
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
        public final String warning;

        AddResult(String ign, String permission, String displayKey, boolean wasUpdate, String warning) {
            this.ign = ign;
            this.permission = permission;
            this.displayKey = displayKey;
            this.wasUpdate = wasUpdate;
            this.warning = warning;
        }
    }
}
