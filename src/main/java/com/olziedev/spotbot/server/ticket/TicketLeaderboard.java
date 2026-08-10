package com.olziedev.spotbot.server.ticket;

import com.olziedev.spotbot.SpotBot;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/**
 * Ticket counts per user, broken down by type, built by scanning every archived transcript.
 * <p>
 * The scan opens every transcript on disk, so results are cached for {@link #CACHE_TTL} and always
 * computed off the JDA thread via {@link #get(Consumer)}.
 */
public class TicketLeaderboard {

    private static final long CACHE_TTL = TimeUnit.MINUTES.toMillis(5);
    private static final Object LOCK = new Object();

    private static volatile TicketLeaderboard cache;

    private final Map<Long, Map<String, Integer>> counts;
    private final int totalTickets;
    private final long created = System.currentTimeMillis();

    private TicketLeaderboard(Map<Long, Map<String, Integer>> counts, int totalTickets) {
        this.counts = counts;
        this.totalTickets = totalTickets;
    }

    /**
     * Hands a leaderboard to the callback, reusing the cached one when it is still fresh and
     * otherwise rescanning on the bot's executor. The callback runs off the JDA thread.
     */
    public static void get(Consumer<TicketLeaderboard> callback) {
        TicketLeaderboard cached = cache;
        if (cached != null && !cached.isStale()) {
            callback.accept(cached);
            return;
        }
        SpotBot.getExecutor().execute(() -> {
            TicketLeaderboard board;
            // Only one scan at a time; anyone who queued behind it picks up the fresh result.
            synchronized (LOCK) {
                TicketLeaderboard current = cache;
                if (current != null && !current.isStale()) {
                    board = current;
                } else {
                    board = compute();
                    cache = board;
                }
            }
            try {
                callback.accept(board);
            } catch (Exception ex) {
                SpotBot.getLogger().error("Couldn't build the ticket leaderboard", ex);
            }
        });
    }

    /** Drops the cached scan, so the next request rebuilds it. */
    public static void invalidate() {
        cache = null;
    }

    private static TicketLeaderboard compute() {
        Map<Long, Map<String, Integer>> counts = new HashMap<>();
        int total = 0;
        for (Long userID : TicketArchive.getArchivedUserIDs()) {
            for (TicketArchive transcript : TicketArchive.getTranscripts(userID)) {
                counts.computeIfAbsent(userID, x -> new HashMap<>()).merge(transcript.getType(), 1, Integer::sum);
                total++;
            }
        }
        return new TicketLeaderboard(counts, total);
    }

    public boolean isStale() {
        return System.currentTimeMillis() - this.created > CACHE_TTL;
    }

    /** Users ranked by total ticket count, highest first. */
    public List<Entry> getOverall() {
        return this.counts.entrySet().stream()
                .map(x -> new Entry(x.getKey(), x.getValue().values().stream().mapToInt(Integer::intValue).sum(), x.getValue()))
                .sorted(Comparator.comparingInt(Entry::getCount).reversed())
                .collect(Collectors.toList());
    }

    /** Users ranked by their count of one ticket type, highest first. Users with none are omitted. */
    public List<Entry> getByType(String type) {
        List<Entry> entries = new ArrayList<>();
        for (Map.Entry<Long, Map<String, Integer>> user : this.counts.entrySet()) {
            Integer count = user.getValue().get(type.toLowerCase());
            if (count == null || count == 0) continue;

            entries.add(new Entry(user.getKey(), count, user.getValue()));
        }
        entries.sort(Comparator.comparingInt(Entry::getCount).reversed());
        return entries;
    }

    /** Every ticket type seen in the archive, alphabetically. */
    public List<String> getTypes() {
        TreeSet<String> types = new TreeSet<>();
        for (Map<String, Integer> user : this.counts.values()) {
            types.addAll(user.keySet());
        }
        return new ArrayList<>(types);
    }

    /** Total ticket count for a single type across all users. */
    public int getTypeTotal(String type) {
        int total = 0;
        for (Map<String, Integer> user : this.counts.values()) {
            total += user.getOrDefault(type.toLowerCase(), 0);
        }
        return total;
    }

    public int getTotalTickets() {
        return this.totalTickets;
    }

    public int getTotalUsers() {
        return this.counts.size();
    }

    /** One user's standing: their count for whatever is being ranked, plus their full breakdown. */
    public static class Entry {

        private final long userID;
        private final int count;
        private final Map<String, Integer> breakdown;

        private Entry(long userID, int count, Map<String, Integer> breakdown) {
            this.userID = userID;
            this.count = count;
            this.breakdown = breakdown;
        }

        public long getUserID() {
            return this.userID;
        }

        public int getCount() {
            return this.count;
        }

        public Map<String, Integer> getBreakdown() {
            return this.breakdown;
        }

        /** The user's types, busiest first, capped at {@code limit} entries. */
        public List<Map.Entry<String, Integer>> getTopTypes(int limit) {
            return this.breakdown.entrySet().stream()
                    .sorted(Map.Entry.<String, Integer>comparingByValue().reversed())
                    .limit(limit)
                    .collect(Collectors.toList());
        }
    }
}