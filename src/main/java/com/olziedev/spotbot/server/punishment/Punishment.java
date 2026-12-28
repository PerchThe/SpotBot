package com.olziedev.spotbot.server.punishment;

import com.olziedev.spotbot.SpotBot;
import com.olziedev.spotbot.managers.DatabaseManager;
import com.olziedev.spotbot.server.SpotServer;
import com.olziedev.spotbot.utils.Callback;
import com.olziedev.spotbot.utils.SpotTimer;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.User;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.Date;
import java.util.concurrent.TimeUnit;

public class Punishment implements Comparable<Punishment> {

    private final long id;
    private long userID;
    private PunishmentType punishmentType;
    private volatile Long time;
    private Long timeFor;
    private Date timeOn;
    private String reason;
    private long executorID;
    private User user;
    private volatile boolean pending;

    private final DatabaseManager manager;

    public Punishment(long id) {
        this.manager = SpotBot.getDatabaseManager();
        this.id = id;

        try {
            manager.execute(con -> {
                try (PreparedStatement ps = con.prepareStatement("SELECT * FROM spot_punishments WHERE id = ?")) {
                    ps.setLong(1, this.id);
                    try (ResultSet result = ps.executeQuery()) {
                        while (result.next()) {
                            this.userID = result.getLong("user_id");
                            this.punishmentType = PunishmentType.valueOf(result.getString("type"));
                            this.pending = result.getBoolean("pending");
                            String timeStr = result.getString("time");
                            this.time = timeStr == null || pending ? null : Long.parseLong(timeStr);
                            String timeForStr = result.getString("time_for");
                            this.timeFor = timeForStr == null ? null : Long.parseLong(timeForStr);
                            this.timeOn = new Date(result.getLong("time_on"));
                            this.reason = result.getString("reason");
                            this.executorID = result.getLong("executor");
                        }
                    }
                }
            });
            SpotBot.getExecutor().schedule(this::updater, 500, TimeUnit.MILLISECONDS);
        } catch (Exception ex) {
            ex.printStackTrace();
        }
    }

    public long getID() {
        return this.id;
    }

    public PunishmentType getPunishmentType() {
        return this.punishmentType;
    }

    public long getUserID() {
        return this.userID;
    }

    public void getUser(Callback<User> callback) {
        manager.getJDA().retrieveUserById(this.userID).queue(callback::call, error -> {});
    }

    public Long getTime() {
        return this.time;
    }

    public Long getTimeFor() {
        return this.timeFor;
    }

    public Date getTimeOn() {
        return this.timeOn;
    }

    public String getReason() {
        return this.reason;
    }

    public boolean isPending() {
        return this.pending;
    }

    public void getExecutor(Callback<User> callback) {
        manager.getJDA().retrieveUserById(this.executorID).queue(callback::call, error -> {});
    }

    public User getExecutor() {
        if (this.user != null) return this.user;

        try {
            return this.user = manager.getJDA().retrieveUserById(this.executorID).complete();
        } catch (Throwable throwable) {
            return null;
        }
    }

    public long getExecutorID() {
        return this.executorID;
    }

    private void updater() {
        if (this.pending) return;

        // Permanent punishments (or non-expiring punishments) have time == null and must NOT auto-expire.
        if (this.time == null) {
            return;
        }

        final long scheduledEnd = this.time;
        this.getUser(user -> {
            SpotBot.getLogger().info("Proceeding punishment update on " + user.getAsTag());
            SpotTimer.schedule(() -> {
                if (this.time == null || this.time != scheduledEnd) return;

                SpotBot.getLogger().info("Punishment expired on " + user.getAsTag());

                this.executeAction(user);
                this.deletePunishment(false);

                this.getExecutor(executor -> user.openPrivateChannel().queue(channel -> {
                    //TODO: send a message here in dms?
                }, error -> {}));
            }, new Date(scheduledEnd));
        });
    }

    private void executeAction(User user) {
        SpotServer spotServer = SpotBot.getServer();
        if (spotServer == null) return;
        Guild guild = spotServer.getGuild();
        if (guild == null || punishmentType == null) return;

        switch (punishmentType) {
            case BAN:
                guild.unban(user).queue(success -> {}, error -> {});
                break;
            case MUTE:
                Member member = guild.getMemberById(user.getIdLong());
                if (member == null || spotServer.getMuteRole() == null) break;

                guild.removeRoleFromMember(member, spotServer.getMuteRole()).queue(success -> {}, error -> {});
                break;
            default:
                break;
        }
    }

    public void expire() {
        this.time = null;

        try {
            manager.execute(con -> {
                try (PreparedStatement ps = con.prepareStatement("UPDATE spot_punishments SET time = ? WHERE id = ?")) {
                    ps.setString(1, null);
                    ps.setLong(2, this.id);
                    ps.executeUpdate();
                }
            });
        } catch (Exception ex) {
            ex.printStackTrace();
        }
    }

    public void setPending(boolean pending) {
        this.pending = pending;
        try {
            manager.execute(con -> {
                if (!pending) {
                    if (this.timeFor == null) this.time = null;
                    else this.time = System.currentTimeMillis() + (this.timeFor * 1000L);
                    try (PreparedStatement ps = con.prepareStatement("UPDATE spot_punishments SET time = ? WHERE id = ?")) {
                        ps.setString(1, this.time == null ? null : String.valueOf(this.time));
                        ps.setLong(2, this.id);
                        ps.executeUpdate();
                    }
                }
                try (PreparedStatement ps = con.prepareStatement("UPDATE spot_punishments SET pending = ? WHERE id = ?")) {
                    ps.setBoolean(1, this.pending);
                    ps.setLong(2, this.id);
                    ps.executeUpdate();
                }
            });
            if (!pending) {
                this.updater();
            }
        } catch (Exception ex) {
            ex.printStackTrace();
        }
    }

    public void deletePunishment() {
        this.deletePunishment(true);
    }

    public void deletePunishment(boolean runRevertAction) {
        if (runRevertAction) {
            this.getUser(this::executeAction);
        }
        this.manager.removePunishment(this);
        this.time = null;

        try {
            manager.execute(con -> {
                try (PreparedStatement ps = con.prepareStatement("DELETE FROM spot_punishments WHERE id = ?")) {
                    ps.setLong(1, this.id);
                    ps.executeUpdate();
                }
            });
        } catch (Exception ex) {
            ex.printStackTrace();
        }
    }

    @Override
    public int compareTo(Punishment punishment) {
        return Long.compare(punishment.getID(), this.id);
    }
}
