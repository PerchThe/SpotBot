package com.olziedev.spotbot.managers;

import com.olziedev.spotbot.SpotBot;
import com.olziedev.spotbot.server.punishment.Punishment;
import com.olziedev.spotbot.server.suggestion.Suggestion;
import com.olziedev.spotbot.server.ticket.Ticket;
import com.olziedev.spotbot.utils.SpotTimer;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.TextChannel;

import java.io.File;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

public class DatabaseManager extends Manager {

    @FunctionalInterface
    public interface SqlConsumer {
        void accept(Connection con) throws Exception;
    }

    @FunctionalInterface
    public interface SqlFunction<T> {
        T apply(Connection con) throws Exception;
    }

    public final Map<Long, Message> cachedMessages = new ConcurrentHashMap<>();
    public final Map<Long, List<Punishment>> cachedPunishments = new ConcurrentHashMap<>();
    public final Map<Long, List<Ticket>> cachedTickets = new ConcurrentHashMap<>();
    private final Map<Long, Suggestion> cachedSuggestions = new ConcurrentHashMap<>();

    private final Object dbLock = new Object();
    private Connection connection;

    public DatabaseManager(JDA jda, SpotBot spotBot) {
        super(jda, spotBot);
    }

    public void execute(SqlConsumer task) throws Exception {
        synchronized (this.dbLock) {
            task.accept(this.getConnection());
        }
    }

    public <T> T query(SqlFunction<T> task) throws Exception {
        synchronized (this.dbLock) {
            return task.apply(this.getConnection());
        }
    }

    @Override
    public void setup() {
        try {
            SpotBot.getLogger().info("Connecting to database...");
            File file = new File(SpotBot.getDataFolder() + File.separator + "data", "database.db");
            if (!file.exists()) {
                file.getParentFile().mkdirs();
                file.createNewFile();
            }
            this.execute(con -> {
                try (Statement st = con.createStatement()) {
                    st.execute("CREATE TABLE IF NOT EXISTS spot_suggestions(id INTEGER PRIMARY KEY AUTOINCREMENT," +
                            " message_id LONG," +
                            " user_id LONG," +
                            " suggestion LONGTEXT)");
                    st.execute("CREATE TABLE IF NOT EXISTS spot_punishments(id INTEGER PRIMARY KEY AUTOINCREMENT," +
                            " user_id LONGTEXT," +
                            " type LONGTEXT," +
                            " time LONG," +
                            " time_for BIGINT," +
                            " time_on LONG," +
                            " reason LONGTEXT," +
                            " pending BOOLEAN," +
                            " executor LONG)");
                    st.execute("CREATE TABLE IF NOT EXISTS spot_tickets(id VARCHAR(255)," +
                            " owner_id LONGTEXT," +
                            " category LONGTEXT," +
                            " embed_message_id LONGTEXT," +
                            " PRIMARY KEY(id))");
                    st.execute("CREATE TABLE IF NOT EXISTS spot_ticket_tags(channel_id LONG PRIMARY KEY," +
                            " ign TEXT," +
                            " display_key TEXT)");
                    try {
                        st.execute("ALTER TABLE spot_suggestions ADD COLUMN members_voted LONGTEXT");
                    } catch (Exception ignored) {}
                }
            });
        } catch (Exception ex) {
            ex.printStackTrace();
        }
        // Periodically clear cached message objects without closing the shared SQLite connection.
        SpotTimer.schedule(s -> this.cachedMessages.clear(), 60 * 60 * 1000L, 60 * 60 * 1000L);
    }

    @Override
    public void load(Runnable runnable) {
        try {
            SpotBot.getLogger().info("Loading punishments...");
            List<Long> punishmentIDs = this.query(con -> {
                List<Long> ids = new ArrayList<>();
                try (PreparedStatement ps = con.prepareStatement("SELECT id FROM spot_punishments");
                     ResultSet result = ps.executeQuery()) {
                    while (result.next()) {
                        ids.add(result.getLong("id"));
                    }
                }
                return ids;
            });
            for (long punishmentID : punishmentIDs) {
                this.addPunishment(new Punishment(punishmentID));
            }
        } catch (Exception ex) {
            ex.printStackTrace();
        }
        try {
            SpotBot.getLogger().info("Loading tickets...");
            List<Long> ticketIDs = this.query(con -> {
                List<Long> ids = new ArrayList<>();
                try (PreparedStatement ps = con.prepareStatement("SELECT id FROM spot_tickets");
                     ResultSet result = ps.executeQuery()) {
                    while (result.next()) {
                        ids.add(result.getLong("id"));
                    }
                }
                return ids;
            });
            for (long ticketID : ticketIDs) {
                this.addTicket(new Ticket(ticketID));
            }
        } catch (Exception ex) {
            ex.printStackTrace();
        }
        try {
            SpotBot.getLogger().info("Loading suggestions...");
            List<Long> suggestionIDs = this.query(con -> {
                List<Long> ids = new ArrayList<>();
                try (PreparedStatement ps = con.prepareStatement("SELECT id FROM spot_suggestions");
                     ResultSet result = ps.executeQuery()) {
                    while (result.next()) {
                        ids.add(result.getLong("id"));
                    }
                }
                return ids;
            });
            for (long suggestionID : suggestionIDs) {
                this.addSuggestion(new Suggestion(suggestionID));
            }
        } catch (Exception ex) {
            ex.printStackTrace();
        }
        runnable.run();
    }

    public void connect(File file) throws Exception {
        synchronized (this.dbLock) {
            Class.forName("org.sqlite.JDBC");
            this.connection = DriverManager.getConnection("jdbc:sqlite:" + file.getAbsolutePath());
            try (Statement st = this.connection.createStatement()) {
                st.execute("PRAGMA busy_timeout = 5000");
                st.execute("PRAGMA journal_mode = WAL");
            } catch (Exception ignored) {
            }
        }
    }

    public Connection getConnection() throws Exception {
        synchronized (this.dbLock) {
            if (this.connection == null || this.connection.isClosed()) {
                this.connect(new File(SpotBot.getDataFolder() + File.separator + "data", "database.db"));
            }
            return this.connection;
        }
    }

    public JDA getJDA() {
        return this.jda;
    }

    public List<Punishment> getPunishments(long user) {
        List<Punishment> list = this.cachedPunishments.get(user);
        return list == null ? new ArrayList<>() : new ArrayList<>(list);
    }

    public void addPunishment(Punishment punishment) {
        this.cachedPunishments.compute(punishment.getUserID(), (k, existing) -> {
            List<Punishment> updated = existing == null ? new ArrayList<>() : new ArrayList<>(existing);
            updated.add(punishment);
            Collections.sort(updated);
            return new CopyOnWriteArrayList<>(updated);
        });
    }

    public void removePunishment(Punishment punishment) {
        this.cachedPunishments.computeIfPresent(punishment.getUserID(), (k, existing) -> {
            List<Punishment> updated = new ArrayList<>(existing);
            updated.remove(punishment);
            Collections.sort(updated);
            return new CopyOnWriteArrayList<>(updated);
        });
    }

    public List<Ticket> getTickets(long user) {
        List<Ticket> list = this.cachedTickets.get(user);
        return list == null ? new ArrayList<>() : new ArrayList<>(list);
    }

    public Ticket getTicket(TextChannel channel) {
        if (channel == null) return null;
        return this.cachedTickets.values().stream()
                .flatMap(List::stream)
                .filter(x -> x.getID() == channel.getIdLong())
                .findFirst()
                .orElse(null);
    }

    public void addTicket(Ticket ticket) {
        if (ticket.getUserID() == -1) return;

        this.cachedTickets.compute(ticket.getUserID(), (k, existing) -> {
            List<Ticket> updated = existing == null ? new CopyOnWriteArrayList<>() : existing;
            updated.add(ticket);
            return updated;
        });
    }

    public void removeTicket(Ticket ticket) {
        this.cachedTickets.computeIfPresent(ticket.getUserID(), (k, existing) -> {
            existing.remove(ticket);
            return existing;
        });
    }

    public void addSuggestion(Suggestion suggestion) {
        this.cachedSuggestions.put(suggestion.getID(), suggestion);
    }

    public void removeSuggestion(Suggestion suggestion) {
        this.cachedSuggestions.remove(suggestion.getID());
    }

    public Map<Long, Suggestion> getSuggestions() {
        return this.cachedSuggestions;
    }

    public Suggestion getSuggestion(long messageID) {
        return this.cachedSuggestions.values().stream().filter(x -> x.getMessageID() == messageID).findFirst().orElse(null);
    }
}
