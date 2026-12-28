package com.olziedev.spotbot.server.punishment;

import com.olziedev.olziecommand.framework.executor.SlashExecutor;
import com.olziedev.spotbot.SpotBot;
import com.olziedev.spotbot.logs.ActionLog;
import com.olziedev.spotbot.managers.DatabaseManager;
import com.olziedev.spotbot.message.SpotMessage;
import com.olziedev.spotbot.utils.Configuration;
import com.olziedev.spotbot.utils.Utils;
import de.leonhard.storage.sections.FlatFileSection;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.Role;
import net.dv8tion.jda.api.entities.TextChannel;

import java.awt.*;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.Date;
import java.util.function.Consumer;

public class PunishmentCreator {

    private final PunishmentType punishmentType;
    private final Long timeEnd;
    private final String reason;

    private final DatabaseManager manager;

    public PunishmentCreator(PunishmentType punishmentType, Long timeEnd, String reason) {
        this.manager = SpotBot.getDatabaseManager();
        this.punishmentType = punishmentType;
        Long time = punishmentType == PunishmentType.WARN ? Long.valueOf(Configuration.getConfig().getLong("settings.punishment.warning.default-time")) : timeEnd;

        this.timeEnd = time == null || time <= 0 ? null : time * 1000L;
        this.reason = reason;
    }

    public PunishmentCreator(FlatFileSection section) {
        this.manager = SpotBot.getDatabaseManager();
        this.punishmentType = section.getEnum("type", PunishmentType.class);
        this.reason = section.getString("reason");

        long time = punishmentType == PunishmentType.WARN ? Configuration.getConfig().getLong("settings.punishment.warning.default-time") : Utils.parseShortTime(section.getString("time"));
        this.timeEnd = time <= 0 ? null : time * 1000L;
    }

    public void create(long user, SlashExecutor cmd, boolean pending) {
        this.create(user, cmd, pending, null);
    }

    public void create(long user, TextChannel channel, boolean pending, Consumer<Punishment> callback) {
        this.createInternal(user, null, channel, pending, callback);
    }

    public void create(long user, SlashExecutor cmd, boolean pending, Consumer<Punishment> callback) {
        this.createInternal(user, cmd, cmd == null ? null : cmd.getChannel(), pending, callback);
    }

    private void createInternal(long user, SlashExecutor cmd, TextChannel fallbackChannel, boolean pending, Consumer<Punishment> callback) {
        Guild guild = cmd != null && cmd.getGuild() != null ? cmd.getGuild() : (SpotBot.getServer() == null ? null : SpotBot.getServer().getGuild());
        if (guild == null) {
            SpotBot.getLogger().warn("Cannot create punishment: guild is null.");
            return;
        }
        Member selfMember = guild.getSelfMember();
        boolean isBotExecutor = (cmd == null || cmd.getMember() == null);
        Member executor = isBotExecutor ? selfMember : cmd.getMember();
        TextChannel textChannel = (cmd != null && cmd.getChannel() != null) ? cmd.getChannel() : fallbackChannel;

        Member userMember = guild.getMemberById(user);
        if (userMember == null) {
            if (cmd != null && !isBotExecutor) {
                new SpotMessage(Configuration.getLang().getSection("lang.member-not-found"), cmd).sendMessage().queue();
            }
            SpotBot.getLogger().info("Punishing cannot be executed, member " + user + " not found in guild!");
            return;
        }
        String punishmentName = this.punishmentType.getName().toLowerCase();
        SpotBot.getLogger().info("Punishing user " + userMember.getEffectiveName() + " with " + punishmentName + " for " + this.reason);
        if (this.punishmentType != PunishmentType.WARN && !pending && !selfMember.canInteract(userMember)) {
            if (cmd != null && textChannel != null && !isBotExecutor) {
                SpotMessage spotMessage = new SpotMessage(Configuration.getLang().getSection("lang.punishment-higher-me"), cmd);
                spotMessage.replaceOptions("%punishment%", punishmentName);
                spotMessage.sendMessage().queue();
            }
            SpotBot.getLogger().info("Punishing cannot be executed, the user is higher than me!");
            return;
        }
        if (this.punishmentType == PunishmentType.WARN && selfMember.getIdLong() == user) {
            if (cmd != null && textChannel != null && !isBotExecutor) {
                SpotMessage spotMessage = new SpotMessage(Configuration.getLang().getSection("lang.punishment-self"), cmd);
                spotMessage.replaceOptions("%punishment%", punishmentName);
                spotMessage.sendMessage().queue();
            }
            SpotBot.getLogger().info("Punishing cannot be executed, why you trying to punish me?");
            return;
        }
        if (!pending && !executor.canInteract(userMember)) {
            if (cmd != null && textChannel != null && !isBotExecutor) {
                SpotMessage spotMessage = new SpotMessage(Configuration.getLang().getSection("lang.punishment-higher-you"), cmd);
                spotMessage.replaceOptions("%punishment%", punishmentName);
                spotMessage.sendMessage().queue();
            }
            SpotBot.getLogger().info("Punishing cannot be executed, the user is higher than " + executor.getEffectiveName() + "!");
            return;
        }
        Date date = new Date();

        Runnable action = () -> {
            //TODO: send a message here before in their dms the user is punished?
            switch (this.punishmentType) {
                case BAN:
                    guild.ban(userMember, 0, reason).queue(success -> {}, error -> {});
                    break;
                case MUTE:
                    Role muteRole = SpotBot.getServer() == null ? null : SpotBot.getServer().getMuteRole();
                    if (muteRole != null) {
                        guild.addRoleToMember(userMember, muteRole).queue(success -> {}, error -> {});
                    }
                    break;
                case KICK:
                    guild.kick(userMember, reason).queue(success -> {}, error -> {});
                    break;
                default:
                    break;
            }
        };
        this.create(x -> {
            if (this.punishmentType == PunishmentType.WARN) {
                long warns = this.manager.getPunishments(user).stream().filter(y -> y.getPunishmentType() == PunishmentType.WARN && y.getTime() != null).count();
                FlatFileSection section = Configuration.getConfig().getSection("settings.punishment.warning.warnings");
                if (section != null && !section.singleLayerKeySet().isEmpty()) {
                    if (section.get(String.valueOf(warns)) == null) {
                        long largestWarn = section.singleLayerKeySet().stream().mapToLong(Long::parseLong).max().orElse(0L);
                        warns = (largestWarn <= 0 || warns < largestWarn) ? -1 : largestWarn;
                    }
                    if (warns != -1) {
                        FlatFileSection escalationSection = section.getSection(String.valueOf(warns));
                        PunishmentType escalatedType = escalationSection.getEnum("type", PunishmentType.class);
                        if (escalatedType != null && escalatedType != PunishmentType.WARN) {
                            SpotBot.getLogger().info("Adding a warning punishment, warns: " + warns);
                            // Always log the triggering warning to ActionLog so strike escalations never skip WarnCommand logging.
                            new ActionLog(userMember, isBotExecutor ? null : executor,
                                    "● Action: **Member Warned (Escalated to " + escalatedType.getName() + ")**\n● Reason: **" + (this.reason == null ? "N/A" : this.reason) + "**",
                                    Color.ORANGE);
                            // For auto-mod callers (cmd == null), still invoke their callback (e.g. delete offending message).
                            if (isBotExecutor && callback != null) {
                                callback.accept(x);
                            }
                            new PunishmentCreator(escalationSection).createInternal(user, cmd, textChannel, false, warn -> {
                                String langKey = isBotExecutor
                                        ? "lang.punishment-created-bot" + (warn.getTimeFor() == null ? "" : "-time")
                                        : "lang.punishment-created" + (warn.getTimeFor() == null ? "" : "-time") + (warn.getReason() == null ? "" : "-reason");
                                SpotMessage spotMessage = new SpotMessage(Configuration.getLang().getSection(langKey), cmd);
                                spotMessage.replaceOptions("%member%", userMember.getAsMention());
                                spotMessage.replaceOptions("%punishment%", warn.getPunishmentType().getOtherName().toLowerCase());
                                spotMessage.replaceOptions("%reason%", warn.getReason() == null ? "N/A" : warn.getReason());
                                spotMessage.replaceOptions("%time%", warn.getTimeFor() == null ? "N/A" : Utils.formatTime(warn.getTimeFor()));
                                if (cmd != null) {
                                    spotMessage.sendMessage().queue();
                                } else if (textChannel != null) {
                                    spotMessage.sendMessage(textChannel).queue();
                                }
                            });
                            action.run();
                            return;
                        }
                    }
                }
            }
            if (isBotExecutor) {
                if (callback != null) callback.accept(x);
                if (cmd != null || textChannel != null) {
                    SpotMessage spotMessage = new SpotMessage(Configuration.getLang().getSection("lang.punishment-created-bot" + (this.timeEnd == null ? "" : "-time")), cmd);
                    spotMessage.replaceOptions("%member%", userMember.getAsMention());
                    spotMessage.replaceOptions("%punishment%", this.punishmentType.getOtherName().toLowerCase());
                    spotMessage.replaceOptions("%reason%", this.reason == null ? "N/A" : this.reason);
                    spotMessage.replaceOptions("%time%", this.timeEnd == null ? "N/A" : Utils.formatTime(this.timeEnd / 1000L));
                    if (cmd != null) {
                        spotMessage.sendMessage().queue();
                    } else {
                        spotMessage.sendMessage(textChannel).queue();
                    }
                }
                action.run();
                return;
            }
            if (callback == null) {
                action.run();
                return;
            }
            callback.accept(x);
            action.run();
        }, this.timeEnd == null ? null : date.getTime() + this.timeEnd, date, user, executor, pending);
    }

    private void create(Consumer<Punishment> callback, Long timeEnd, Date date, long user, Member executor, boolean pending) {
        // remove the old same type of punishment if they had one (without reverting the action, since we're replacing it).
        if (this.punishmentType != PunishmentType.WARN) {
            manager.getPunishments(user).stream()
                    .filter(x -> x.getPunishmentType() == this.punishmentType)
                    .forEach(old -> old.deletePunishment(false));
        }
        try {
            Long generatedId = manager.query(con -> {
                try (PreparedStatement ps = con.prepareStatement("INSERT INTO spot_punishments(user_id, type, time, time_for, time_on, reason, executor, pending) VALUES(?, ?, ?, ?, ?, ?, ?, ?)", Statement.RETURN_GENERATED_KEYS)) {
                    ps.setLong(1, user);
                    ps.setString(2, this.punishmentType.name());
                    ps.setString(3, timeEnd == null ? null : String.valueOf(timeEnd));
                    ps.setString(4, timeEnd == null ? null : String.valueOf((timeEnd - date.getTime()) / 1000L));
                    ps.setLong(5, date.getTime());
                    ps.setString(6, this.reason);
                    ps.setLong(7, executor.getIdLong());
                    ps.setBoolean(8, pending);
                    ps.executeUpdate();
                    try (ResultSet rs = ps.getGeneratedKeys()) {
                        return rs.next() ? rs.getLong(1) : null;
                    }
                }
            });
            if (generatedId != null) {
                Punishment punishment = new Punishment(generatedId);
                this.manager.addPunishment(punishment);
                if (callback != null) callback.accept(punishment);
            }
        } catch (Exception ex) {
            ex.printStackTrace();
        }
    }
}
