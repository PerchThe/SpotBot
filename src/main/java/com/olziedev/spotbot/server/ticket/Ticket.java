package com.olziedev.spotbot.server.ticket;

import com.olziedev.spotbot.SpotBot;
import com.olziedev.spotbot.managers.DatabaseManager;
import com.olziedev.spotbot.message.SpotMessage;
import com.olziedev.spotbot.utils.Configuration;
import net.dv8tion.jda.api.entities.*;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

public class Ticket {

    private final long id;
    private long userID = -1;
    private String category;
    private Message embedMessage;

    private final DatabaseManager manager;

    public Ticket(long id) {
        this.manager = SpotBot.getDatabaseManager();
        this.id = id;

        TextChannel textChannel = this.getTextChannel();
        if (textChannel == null) {
            this.deleteTicket();
            return;
        }

        try {
            manager.execute(con -> {
                try (PreparedStatement ps = con.prepareStatement("SELECT * FROM spot_tickets WHERE id = ?")) {
                    ps.setLong(1, this.id);
                    try (ResultSet result = ps.executeQuery()) {
                        while (result.next()) {
                            this.userID = result.getLong("owner_id");
                            this.category = result.getString("category");
                            long embedMsgId = result.getLong("embed_message_id");
                            if (embedMsgId > 0) {
                                textChannel.retrieveMessageById(embedMsgId).queue(m -> this.embedMessage = m, f -> {
                                });
                            }
                        }
                    }
                }
            });
        } catch (Exception ex) {
            ex.printStackTrace();
        }
    }

    public boolean isOwner(Member member) {
        long user = this.userID;
        return member != null && member.getIdLong() == user;
    }

    public long getID() {
        return this.id;
    }

    public TextChannel getTextChannel() {
        return manager.getJDA().getTextChannelById(this.id);
    }

    public long getUserID() {
        return this.userID;
    }

    public TicketCategory getCategory() {
        return SpotBot.getServer().getTicketCreator().getCategories().stream().filter(x -> x.getKey().equals(this.category)).findFirst().orElse(null);
    }

    public void deleteTicket() {
        manager.removeTicket(this);

        try {
            manager.execute(con -> {
                try (PreparedStatement ps = con.prepareStatement("DELETE FROM spot_tickets WHERE id = ?")) {
                    ps.setLong(1, this.id);
                    ps.executeUpdate();
                }
            });
        } catch (Exception ex) {
            ex.printStackTrace();
        }
    }

    public void close(Member closed, long date) {
        TextChannel channel = this.getTextChannel();
        if (channel == null) return;
        new TicketTranscript(this).createTranscript(url -> {
            if (url == null) return;

            User creatorUser = this.manager.jda.getUserById(this.userID);
            String creator = creatorUser == null ? "Null (Member Left)?" : creatorUser.getAsTag();
            String closedTag = closed == null ? "Unknown" : closed.getUser().getAsTag();
            TicketCategory cat = this.getCategory();
            String categoryLabel = cat == null ? (this.category == null ? "Unknown" : this.category) : cat.getLabel();

            if (Configuration.getConfig().getBoolean("settings.ticket.send-transcript-to-added-users")) {
                List<Member> members = new ArrayList<>(channel.getMemberPermissionOverrides()).stream()
                        .filter(PermissionOverride::isMemberOverride)
                        .map(PermissionOverride::getMember)
                        .filter(Objects::nonNull)
                        .collect(Collectors.toList());
                for (Member member : members) {
                    if (member.getIdLong() == manager.jda.getSelfUser().getIdLong()) continue;

                    String langKey = member.getIdLong() == this.userID ? "lang.transcript-user-sent-owner" : "lang.transcript-user-sent";
                    try {
                        PrivateChannel dm = member.getUser().openPrivateChannel().complete();
                        SpotMessage spotMessage = new SpotMessage(Configuration.getLang().getSection(langKey), null);
                        spotMessage.replaceOptions("%closed%", closedTag);
                        spotMessage.replaceOptions("%creator%", creator);
                        spotMessage.replaceOptions("%category%", categoryLabel);
                        spotMessage.replaceOptions("%date%", "<t:" + date + ">");
                        spotMessage.replaceOptions("%url%", url);
                        if (spotMessage.hasEmbed()) {
                            spotMessage.getSpotEmbed().replaceOptions("%closed%", closedTag);
                            spotMessage.getSpotEmbed().replaceOptions("%creator%", creator);
                            spotMessage.getSpotEmbed().replaceOptions("%category%", categoryLabel);
                            spotMessage.getSpotEmbed().replaceOptions("%date%", "<t:" + date + ">");
                            spotMessage.getSpotEmbed().replaceOptions("%url%", url);
                        }
                        spotMessage.sendMessage(dm).complete();
                    } catch (Throwable ignored) {
                    }
                }
            }
            try {
                TextChannel textChannel = manager.getJDA().getTextChannelById(Configuration.getConfig().getLong("settings.ticket.transcript-channel-id"));
                if (textChannel != null) {
                    SpotMessage spotMessage = new SpotMessage(Configuration.getLang().getSection("lang.transcript-sent"), null);
                    spotMessage.replaceOptions("%closed%", closedTag);
                    spotMessage.replaceOptions("%creator%", creator);
                    spotMessage.replaceOptions("%category%", categoryLabel);
                    spotMessage.replaceOptions("%date%", "<t:" + date + ">");
                    spotMessage.replaceOptions("%url%", url);
                    if (spotMessage.hasEmbed()) {
                        spotMessage.getSpotEmbed().replaceOptions("%closed%", closedTag);
                        spotMessage.getSpotEmbed().replaceOptions("%creator%", creator);
                        spotMessage.getSpotEmbed().replaceOptions("%category%", categoryLabel);
                        spotMessage.getSpotEmbed().replaceOptions("%date%", "<t:" + date + ">");
                        spotMessage.getSpotEmbed().replaceOptions("%url%", url);
                    }
                    spotMessage.sendMessage(textChannel).complete();
                }
            } catch (Throwable ex) {
                ex.printStackTrace();
            }
            channel.delete().queue(success -> {}, error -> {});
        });
    }
}
