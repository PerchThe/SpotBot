package com.olziedev.spotbot.server.suggestion;

import com.olziedev.spotbot.SpotBot;
import com.olziedev.spotbot.managers.DatabaseManager;
import com.olziedev.spotbot.message.SpotMessage;
import com.olziedev.spotbot.utils.Configuration;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.entities.*;
import net.dv8tion.jda.api.interactions.InteractionHook;
import net.dv8tion.jda.api.interactions.components.ComponentInteraction;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.stream.Collectors;

public class Suggestion {

    private final long id;
    private long messageID;
    private long userID;
    private String suggestion;
    private Map<Long, SuggestionStatus> membersVoted;

    private final DatabaseManager manager;

    public Suggestion(long id) {
        this.manager = SpotBot.getDatabaseManager();
        this.id = id;
        this.membersVoted = new ConcurrentHashMap<>();

        try {
            manager.execute(con -> {
                try (PreparedStatement ps = con.prepareStatement("SELECT * FROM spot_suggestions WHERE id = ?")) {
                    ps.setLong(1, this.id);
                    try (ResultSet result = ps.executeQuery()) {
                        while (result.next()) {
                            this.messageID = result.getLong("message_id");
                            this.userID = result.getLong("user_id");
                            this.suggestion = result.getString("suggestion");
                            String votedStr = result.getString("members_voted");
                            if (votedStr != null && !votedStr.isEmpty()) {
                                for (String s : votedStr.split(",")) {
                                    String[] split = s.split(":");
                                    if (split.length != 2) continue;
                                    try {
                                        this.membersVoted.put(Long.parseLong(split[0]), SuggestionStatus.valueOf(split[1]));
                                    } catch (IllegalArgumentException ignored) {
                                    }
                                }
                            }
                        }
                    }
                }
            });
        } catch (Exception ex) {
            ex.printStackTrace();
        }
    }

    public long getID() {
        return this.id;
    }

    public long getMessageID() {
        return this.messageID;
    }

    public long getUserID() {
        return this.userID;
    }

    public String getSuggestion() {
        return this.suggestion;
    }

    public void approve(String reason, Member member, Consumer<Long> callback) {
        TextChannel channel = manager.getJDA().getTextChannelById(Configuration.getConfig().getLong("settings.suggestion.channel-id"));
        TextChannel acceptedChannel = manager.getJDA().getTextChannelById(Configuration.getConfig().getLong("settings.suggestion.accepted-channel-id"));
        if (channel == null || acceptedChannel == null) return;

        SpotMessage spotMessage = new SpotMessage(Configuration.getConfig().getSection("settings.suggestion.suggestion-message-accepted"), null);
        StringBuilder results = new StringBuilder();
        channel.retrieveMessageById(this.messageID).queue(msg -> {
            Arrays.stream(SuggestionStatus.values()).forEach(x -> {
                results.append("**").append(Configuration.getConfig().getString("settings.suggestion." + x.name().toLowerCase() + "-reaction")).append(": ").append(x.getMembers(this.membersVoted).size()).append("**\n");
            });
            if (spotMessage.hasEmbed()) {
                User user = manager.getJDA().getUserById(this.userID);
                spotMessage.getSpotEmbed().replaceOptions("%response%", reason == null ? "N/A" : reason);
                spotMessage.getSpotEmbed().replaceOptions("%suggestion%", suggestion == null ? "" : suggestion);
                spotMessage.getSpotEmbed().replaceOptions("%suggestion_id%", String.valueOf(id));
                spotMessage.getSpotEmbed().replaceOptions("%member%", user == null ? "<@" + this.userID + ">" : user.getAsMention());
                spotMessage.getSpotEmbed().replaceOptions("%member_id%", String.valueOf(this.userID));
                spotMessage.getSpotEmbed().replaceOptions("%results%", results.toString());
                spotMessage.getSpotEmbed().replaceOptions("%accepted_member%", member == null ? "Unknown" : member.getAsMention());
                spotMessage.getSpotEmbed().replaceOptions("%agree_amount%", String.valueOf(SuggestionStatus.AGREE.getMembers(this.membersVoted).size()));
                spotMessage.getSpotEmbed().replaceOptions("%disagree_amount%", String.valueOf(SuggestionStatus.DISAGREE.getMembers(this.membersVoted).size()));
                String thumb = user != null ? user.getEffectiveAvatarUrl() : (member != null ? member.getEffectiveAvatarUrl() : null);
                spotMessage.getSpotEmbed().getEmbedBuilder().setThumbnail(thumb);
            }
            spotMessage.sendMessage(acceptedChannel).setActionRows().queue(x -> {
                if (callback != null) callback.accept(x.getIdLong());
            });
            msg.delete().queue(null, err -> {});
            this.delete();
        }, err -> {});
    }

    public void deny(String reason, Member member, Consumer<Long> callback) {
        TextChannel channel = manager.getJDA().getTextChannelById(Configuration.getConfig().getLong("settings.suggestion.channel-id"));
        TextChannel deniedChannel = manager.getJDA().getTextChannelById(Configuration.getConfig().getLong("settings.suggestion.denied-channel-id"));
        if (channel == null || deniedChannel == null) return;

        SpotMessage spotMessage = new SpotMessage(Configuration.getConfig().getSection("settings.suggestion.suggestion-message-denied"), null);
        StringBuilder results = new StringBuilder();
        channel.retrieveMessageById(this.messageID).queue(msg -> {
            Arrays.stream(SuggestionStatus.values()).forEach(x -> {
                results.append("**").append(Configuration.getConfig().getString("settings.suggestion." + x.name().toLowerCase() + "-reaction")).append(": ").append(x.getMembers(this.membersVoted).size()).append("**\n");
            });
            if (spotMessage.hasEmbed()) {
                User user = manager.getJDA().getUserById(this.userID);
                spotMessage.getSpotEmbed().replaceOptions("%response%", reason == null ? "N/A" : reason);
                spotMessage.getSpotEmbed().replaceOptions("%suggestion%", suggestion == null ? "" : suggestion);
                spotMessage.getSpotEmbed().replaceOptions("%suggestion_id%", String.valueOf(id));
                spotMessage.getSpotEmbed().replaceOptions("%member%", user == null ? "<@" + this.userID + ">" : user.getAsMention());
                spotMessage.getSpotEmbed().replaceOptions("%member_id%", String.valueOf(this.userID));
                spotMessage.getSpotEmbed().replaceOptions("%results%", results.toString());
                spotMessage.getSpotEmbed().replaceOptions("%rejected_member%", member == null ? "Unknown" : member.getAsMention());
                spotMessage.getSpotEmbed().replaceOptions("%agree_amount%", String.valueOf(SuggestionStatus.AGREE.getMembers(this.membersVoted).size()));
                spotMessage.getSpotEmbed().replaceOptions("%disagree_amount%", String.valueOf(SuggestionStatus.DISAGREE.getMembers(this.membersVoted).size()));
                String thumb = user != null ? user.getEffectiveAvatarUrl() : (member != null ? member.getEffectiveAvatarUrl() : null);
                spotMessage.getSpotEmbed().getEmbedBuilder().setThumbnail(thumb);
            }
            spotMessage.sendMessage(deniedChannel).setActionRows().queue(x -> {
                if (callback != null) callback.accept(x.getIdLong());
            });
            msg.delete().queue(null, err -> {});
            this.delete();
        }, err -> {});
    }

    public void consider() {
        TextChannel channel = manager.getJDA().getTextChannelById(Configuration.getConfig().getLong("settings.suggestion.channel-id"));
        if (channel == null) return;

        channel.retrieveMessageById(this.messageID).queue(m -> {
            SpotMessage spotMessage = new SpotMessage(Configuration.getConfig().getSection("settings.suggestion.suggestion-message-considered"), null, embed -> {
                if (m.getEmbeds().isEmpty()) return;
                MessageEmbed messageEmbed = m.getEmbeds().get(0);
                MessageEmbed.Field field = messageEmbed.getFields().stream()
                        .filter(x -> x.getName() != null && x.getName().contains("Note by"))
                        .findFirst().orElse(null);
                if (field == null) return;

                embed.addField(field);
            });
            if (spotMessage.hasEmbed()) {
                User user = manager.getJDA().getUserById(this.userID);
                spotMessage.getSpotEmbed().replaceOptions("%suggestion%", suggestion == null ? "" : suggestion);
                spotMessage.getSpotEmbed().replaceOptions("%suggestion_id%", String.valueOf(id));
                spotMessage.getSpotEmbed().replaceOptions("%member%", user == null ? "<@" + this.userID + ">" : user.getAsMention());
                spotMessage.getSpotEmbed().replaceOptions("%member_id%", String.valueOf(this.userID));
                spotMessage.getSpotEmbed().replaceOptions("%agree_amount%", String.valueOf(SuggestionStatus.AGREE.getMembers(this.membersVoted).size()));
                spotMessage.getSpotEmbed().replaceOptions("%disagree_amount%", String.valueOf(SuggestionStatus.DISAGREE.getMembers(this.membersVoted).size()));
                spotMessage.getSpotEmbed().getEmbedBuilder().setThumbnail(user == null ? null : user.getEffectiveAvatarUrl());
            }
            spotMessage.editMessage(m).setActionRows().queue(null, err -> {});
        }, err -> {});
    }

    public void setNote(String note, Member member) {
        TextChannel channel = manager.getJDA().getTextChannelById(Configuration.getConfig().getLong("settings.suggestion.channel-id"));
        if (channel == null || member == null) return;

        channel.retrieveMessageById(this.messageID).queue(m -> {
            if (m.getEmbeds().isEmpty()) return;
            MessageEmbed messageEmbed = m.getEmbeds().get(0);
            EmbedBuilder embedBuilder = new EmbedBuilder(messageEmbed);

            embedBuilder.clearFields();
            embedBuilder.addField("Note by " + member.getUser().getAsTag(), (note == null ? "" : note) + "\n\u200E", false);
            messageEmbed.getFields().stream()
                    .filter(x -> x.getName() == null || !x.getName().contains("Note by"))
                    .forEach(embedBuilder::addField);
            m.editMessageEmbeds(embedBuilder.build()).queue(null, err -> {});
        }, err -> {});
    }

    public void delete() {
        manager.removeSuggestion(this);

        try {
            manager.execute(con -> {
                try (PreparedStatement ps = con.prepareStatement("DELETE FROM spot_suggestions WHERE id = ?")) {
                    ps.setLong(1, this.id);
                    ps.executeUpdate();
                }
            });
        } catch (Exception ex) {
            ex.printStackTrace();
        }
    }

    public Map<Long, SuggestionStatus> getMembersVoted() {
        return this.membersVoted;
    }

    public void setMembersVoted(Map<Long, SuggestionStatus> membersVoted, ComponentInteraction event) {
        this.membersVoted = membersVoted == null ? new ConcurrentHashMap<>() : membersVoted;

        try {
            String serialized = this.membersVoted.isEmpty() ? null : this.membersVoted.entrySet().stream()
                    .map(x -> x.getKey() + ":" + x.getValue())
                    .collect(Collectors.joining(","));
            manager.execute(con -> {
                try (PreparedStatement ps = con.prepareStatement("UPDATE spot_suggestions SET members_voted = ? WHERE id = ?")) {
                    ps.setString(1, serialized);
                    ps.setLong(2, this.id);
                    ps.executeUpdate();
                }
            });
        } catch (Exception ex) {
            ex.printStackTrace();
        }
        SpotMessage spotMessage = new SpotMessage(Configuration.getConfig().getSection("settings.suggestion.suggestion-message"), null);
        User user = manager.getJDA().getUserById(this.userID);
        if (spotMessage.hasEmbed()) {
            spotMessage.getSpotEmbed().replaceOptions("%suggestion%", suggestion == null ? "" : suggestion);
            spotMessage.getSpotEmbed().replaceOptions("%suggestion_id%", String.valueOf(id));
            spotMessage.getSpotEmbed().replaceOptions("%member%", user == null ? "<@" + this.userID + ">" : user.getAsTag());
            spotMessage.getSpotEmbed().replaceOptions("%member_id%", user == null ? String.valueOf(this.userID) : user.getId());
            spotMessage.getSpotEmbed().replaceOptions("%member_avatar%", user == null ? "" : user.getEffectiveAvatarUrl());
            spotMessage.getSpotEmbed().replaceOptions("%agree_amount%", String.valueOf(SuggestionStatus.AGREE.getMembers(this.membersVoted).size()));
            spotMessage.getSpotEmbed().replaceOptions("%disagree_amount%", String.valueOf(SuggestionStatus.DISAGREE.getMembers(this.membersVoted).size()));
            if (user != null) {
                spotMessage.getSpotEmbed().getEmbedBuilder().setThumbnail(user.getEffectiveAvatarUrl());
            }
        }
        spotMessage.editMessage(event).queue(null, err -> {});
    }

    public static void create(String suggestionText, Member member, Consumer<Suggestion> callback) {
        DatabaseManager manager = SpotBot.getDatabaseManager();
        TextChannel channel = manager.getJDA().getTextChannelById(Configuration.getConfig().getLong("settings.suggestion.channel-id"));
        if (channel == null || member == null) {
            if (callback != null) callback.accept(null);
            return;
        }

        Suggestion suggestion = null;
        try {
            Long generatedId = manager.query(con -> {
                try (PreparedStatement ps = con.prepareStatement("INSERT INTO spot_suggestions(suggestion, user_id) VALUES(?, ?)", Statement.RETURN_GENERATED_KEYS)) {
                    ps.setString(1, suggestionText);
                    ps.setLong(2, member.getIdLong());
                    ps.executeUpdate();
                    try (ResultSet rs = ps.getGeneratedKeys()) {
                        return rs.next() ? rs.getLong(1) : null;
                    }
                }
            });
            if (generatedId != null) {
                suggestion = new Suggestion(generatedId);
                manager.addSuggestion(suggestion);
            }
        } catch (Exception ex) {
            ex.printStackTrace();
        }
        if (suggestion == null) {
            if (callback != null) callback.accept(null);
            return;
        }

        SpotMessage spotMessage = new SpotMessage(Configuration.getConfig().getSection("settings.suggestion.suggestion-message"), null);
        if (spotMessage.hasEmbed()) {
            spotMessage.getSpotEmbed().replaceOptions("%suggestion%", suggestion.suggestion == null ? "" : suggestion.suggestion);
            spotMessage.getSpotEmbed().replaceOptions("%suggestion_id%", String.valueOf(suggestion.id));
            spotMessage.getSpotEmbed().replaceOptions("%member%", member.getUser().getAsTag());
            spotMessage.getSpotEmbed().replaceOptions("%member_id%", member.getId());
            spotMessage.getSpotEmbed().replaceOptions("%member_avatar%", member.getEffectiveAvatarUrl());
            spotMessage.getSpotEmbed().replaceOptions("%agree_amount%", "0");
            spotMessage.getSpotEmbed().replaceOptions("%disagree_amount%", "0");
            spotMessage.getSpotEmbed().getEmbedBuilder().setThumbnail(member.getEffectiveAvatarUrl());
        }
        Suggestion finalSuggestion = suggestion;
        spotMessage.sendMessage(channel).queue(m -> {
            try {
                manager.execute(con -> {
                    try (PreparedStatement ps = con.prepareStatement("UPDATE spot_suggestions SET message_id = ? WHERE id = ?")) {
                        ps.setLong(1, m.getIdLong());
                        ps.setLong(2, finalSuggestion.id);
                        ps.executeUpdate();
                    }
                });
            } catch (Exception ex) {
                ex.printStackTrace();
            }
            finalSuggestion.messageID = m.getIdLong();
            if (callback != null) callback.accept(finalSuggestion);
            m.createThreadChannel("Thread for suggestion " + finalSuggestion.id).queue(null, err -> {});
        });
    }
}
