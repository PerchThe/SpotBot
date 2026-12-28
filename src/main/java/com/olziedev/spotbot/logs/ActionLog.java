package com.olziedev.spotbot.logs;

import com.olziedev.spotbot.SpotBot;
import com.olziedev.spotbot.message.SpotMessage;
import com.olziedev.spotbot.utils.Configuration;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.entities.TextChannel;
import net.dv8tion.jda.api.entities.User;
import net.dv8tion.jda.api.requests.restaction.MessageAction;

import javax.annotation.Nullable;
import java.awt.*;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;

public class ActionLog {

    public ActionLog(Member member, String content, Color level, MessageEmbed.Field... extraFields) {
        this(member, content, null, level, extraFields);
    }

    public ActionLog(Member member, String content, java.util.List<Message.Attachment> attachments, Color level, MessageEmbed.Field... extraFields) {
        this(member, (Member) null, content, attachments, level, extraFields);
    }

    public ActionLog(Member member, @Nullable Member executor, String content, Color level, MessageEmbed.Field... extraFields) {
        this(member, executor == null ? null : executor.getUser(), content, null, level, extraFields);
    }

    public ActionLog(Member member, @Nullable Member executor, String content, java.util.List<Message.Attachment> attachments, Color level, MessageEmbed.Field... extraFields) {
        this(member, executor == null ? null : executor.getUser(), content, attachments, level, extraFields);
    }

    public ActionLog(Member member, User executor, String content, Color level, MessageEmbed.Field... extraFields) {
        this(member, executor, content, null, level, extraFields);
    }

    public ActionLog(Member member, User executor, String content, List<Message.Attachment> attachments, Color level, MessageEmbed.Field... extraFields) {
        if (SpotBot.getServer() == null) return;
        TextChannel logChannel = SpotBot.getServer().getLogChannel();
        if (logChannel == null) return;

        SpotMessage spotMessage = new SpotMessage(Configuration.getConfig().getSection("settings.logging.message"), null);
        if (!spotMessage.hasEmbed()) {
            SpotBot.getLogger().info("Action logger doesn't have an embed!");
            return;
        }
        String safeContent = content == null ? "N/A" : content;
        String executorName = executor == null ? "N/A" : executor.getAsTag();
        spotMessage.replaceOptions("%action%", safeContent);
        spotMessage.replaceOptions("%user%", executorName);

        spotMessage.getSpotEmbed().replaceOptions("%action%", safeContent);
        spotMessage.getSpotEmbed().replaceOptions("%user%", executorName);
        MessageEmbed oldEmbed = spotMessage.getSpotEmbed().build();
        EmbedBuilder eb = spotMessage.getSpotEmbed().getEmbedBuilder();

        String thumbnailUrl = null;
        if (member != null) {
            thumbnailUrl = member.getEffectiveAvatarUrl();
        } else if (SpotBot.getServer().getGuild() != null) {
            thumbnailUrl = SpotBot.getServer().getGuild().getIconUrl();
        }
        eb.setColor(level).setThumbnail(thumbnailUrl);
        if (oldEmbed.getFooter() != null) eb.setFooter(oldEmbed.getFooter().getText(), executor == null ? null : executor.getEffectiveAvatarUrl());

        if (extraFields != null) {
            for (MessageEmbed.Field fields : extraFields) {
                if (fields != null) eb.addField(fields);
            }
        }

        MessageEmbed built = eb.build();
        List<Message.Attachment> safeAttachments = attachments == null ? Collections.emptyList() : attachments;
        if (safeAttachments.isEmpty()) {
            logChannel.sendMessageEmbeds(built).queue(null, err -> {});
            return;
        }

        SpotBot.getExecutor().submit(() -> {
            MessageAction action = logChannel.sendMessageEmbeds(built);
            for (Message.Attachment attachment : safeAttachments) {
                if (attachment == null) continue;
                try {
                    action = action.addFile(attachment.retrieveInputStream().get(15, TimeUnit.SECONDS), attachment.getFileName());
                } catch (Exception ex) {
                    ex.printStackTrace();
                }
            }
            action.queue(null, err -> {});
        });
    }
}
