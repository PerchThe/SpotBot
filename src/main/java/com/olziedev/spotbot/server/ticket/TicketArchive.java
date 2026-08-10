package com.olziedev.spotbot.server.ticket;

import com.olziedev.spotbot.SpotBot;
import com.olziedev.spotbot.utils.Configuration;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Represents a single archived transcript on disk, as created by {@link TicketTranscript}.
 * <p>
 * Transcripts are written to {@code settings.ticket.local-html/<userID>/<id>.html} and served from
 * {@code settings.ticket.url/<userID>/<id>.html}. The exporter writes the Discord channel name into
 * the document title, e.g. {@code <title>Evergreen - customtag-cinna_munch</title>}, so the ticket
 * type is the part of the channel name before the first hyphen.
 */
public class TicketArchive {

    private static final Pattern TITLE = Pattern.compile("<title>(.*?)</title>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    // The title lives in the <head>, so there is no reason to read a multi-megabyte transcript in full.
    private static final int MAX_TITLE_SCAN = 64 * 1024;

    private final long userID;
    private final String fileName;
    private final String title;
    private final String type;
    private final String url;
    private final long created;

    private TicketArchive(long userID, File file, String title) {
        this.userID = userID;
        this.fileName = file.getName();
        this.title = title;
        this.type = parseType(title);
        this.url = Configuration.getConfig().getString("settings.ticket.url") + "/" + userID + "/" + file.getName();
        this.created = file.lastModified();
    }

    /**
     * Every archived transcript belonging to the given user, newest first.
     * Returns an empty list when the user has never had a ticket closed.
     */
    public static List<TicketArchive> getTranscripts(long userID) {
        File folder = new File(Configuration.getConfig().getString("settings.ticket.local-html"), String.valueOf(userID));
        File[] files = folder.listFiles((dir, name) -> name.toLowerCase().endsWith(".html"));
        if (files == null) return Collections.emptyList();

        List<TicketArchive> transcripts = new ArrayList<>();
        for (File file : files) {
            if (!file.isFile()) continue;

            String title = readTitle(file);
            if (title == null) continue;

            transcripts.add(new TicketArchive(userID, file, title));
        }
        transcripts.sort(Comparator.comparingLong(TicketArchive::getCreated).reversed());
        return transcripts;
    }

    /**
     * Every Discord user ID that has at least one archived transcript folder on disk.
     */
    public static List<Long> getArchivedUserIDs() {
        File root = new File(Configuration.getConfig().getString("settings.ticket.local-html"));
        File[] folders = root.listFiles(File::isDirectory);
        if (folders == null) return Collections.emptyList();

        List<Long> users = new ArrayList<>();
        for (File folder : folders) {
            try {
                users.add(Long.parseLong(folder.getName()));
            } catch (NumberFormatException ignored) {
                // Not a user folder (the site's own assets, admin pages, etc).
            }
        }
        return users;
    }

    private static String readTitle(File file) {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
            StringBuilder head = new StringBuilder();
            char[] buffer = new char[8192];
            int read;
            while ((read = reader.read(buffer)) != -1) {
                head.append(buffer, 0, read);

                Matcher matcher = TITLE.matcher(head);
                if (matcher.find()) return matcher.group(1).trim();
                if (head.length() >= MAX_TITLE_SCAN) break;
            }
        } catch (Exception ex) {
            SpotBot.getLogger().warn("Couldn't read transcript " + file.getName() + ": " + ex.getMessage());
        }
        return null;
    }

    /**
     * Pulls the ticket type out of a document title. The server name may itself contain " - "
     * (e.g. "The Nest SMP"), so the channel name is everything after the *last* separator, and the
     * type is everything in that before the *first* hyphen, since usernames may contain hyphens.
     */
    private static String parseType(String title) {
        int separator = title.lastIndexOf(" - ");
        String channel = separator == -1 ? title : title.substring(separator + 3);
        int hyphen = channel.indexOf('-');
        return (hyphen == -1 ? channel : channel.substring(0, hyphen)).trim().toLowerCase();
    }

    /**
     * The configured category for a raw ticket type, or null if the category has since been renamed
     * or removed from the config.
     */
    public static TicketCategory getCategory(String type) {
        return SpotBot.getServer().getTicketCreator().getCategories().stream()
                .filter(x -> x.getName() != null && type.equalsIgnoreCase(parseType(x.getName())))
                .findFirst()
                .orElse(null);
    }

    /** The category's configured label when it still exists, otherwise the raw type. */
    public static String getDisplayName(String type) {
        TicketCategory category = getCategory(type);
        return category == null ? type : category.getLabel();
    }

    /**
     * The configured category this transcript's type belongs to, or null if the category has since
     * been renamed or removed from the config.
     */
    public TicketCategory getCategory() {
        return getCategory(this.type);
    }

    /** The category's configured label when it still exists, otherwise the raw type from the title. */
    public String getDisplayName() {
        return getDisplayName(this.type);
    }

    public String getEmoji() {
        TicketCategory category = this.getCategory();
        return category == null ? "" : category.getEmoji();
    }

    public long getUserID() {
        return this.userID;
    }

    public String getFileName() {
        return this.fileName;
    }

    public String getTitle() {
        return this.title;
    }

    public String getType() {
        return this.type;
    }

    public String getURL() {
        return this.url;
    }

    /** Last-modified time of the transcript file in millis, i.e. roughly when the ticket was closed. */
    public long getCreated() {
        return this.created;
    }
}