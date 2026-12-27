package com.olziedev.spotbot.events.listeners.ticket;

import com.olziedev.spotbot.SpotBot;
import com.olziedev.spotbot.events.SpotEvent;
import com.olziedev.spotbot.managers.DatabaseManager;
import com.olziedev.spotbot.server.ticket.Ticket;
import com.olziedev.spotbot.server.ticket.TicketCreator;
import com.olziedev.spotbot.utils.MinecraftTagRenderer;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.TextChannel;
import net.dv8tion.jda.api.events.message.guild.GuildMessageReceivedEvent;
import org.jetbrains.annotations.NotNull;

import java.awt.Color;
import java.util.List;

public class TagPreviewEvent extends SpotEvent {

    public TagPreviewEvent(JDA jda, DatabaseManager manager) {
        super(jda, manager);
    }

    @Override
    public void onGuildMessageReceived(@NotNull GuildMessageReceivedEvent event) {
        if (event.getAuthor().isBot() || event.isWebhookMessage()) return;

        TextChannel channel = event.getChannel();
        if (TicketCreator.isInQuestionSetup(channel.getIdLong())) return;
        Ticket ticket = this.manager.getTicket(channel);
        boolean isTagChannel = channel.getName().toLowerCase().startsWith("customtag-");
        if (ticket == null && !isTagChannel) return;

        String raw = event.getMessage().getContentRaw();
        if (!MinecraftTagRenderer.containsMinecraftFormatting(raw)) return;

        List<String> tagBlocks = MinecraftTagRenderer.extractTagBlocks(raw);
        if (tagBlocks.isEmpty()) return;

        String displayName = event.getMember() != null
                ? event.getMember().getEffectiveName()
                : event.getAuthor().getName();

        SpotBot.getExecutor().submit(() -> {
            int count = 0;
            for (String tag : tagBlocks) {
                if (count >= 3) break; // Safety cap per message
                try {
                    byte[] png = MinecraftTagRenderer.renderTagPreview(tag, displayName);
                    EmbedBuilder embed = new EmbedBuilder()
                            .setTitle("Minecraft Tag Preview")
                            .setDescription("Here's how your tag will look in Minecraft! Let us know if you'd like any changes.")
                            .setColor(new Color(0x7DB597))
                            .setImage("attachment://tag-preview.png");

                    channel.sendMessageEmbeds(embed.build())
                            .addFile(png, "tag-preview.png")
                            .queue();
                    count++;
                } catch (Exception ex) {
                    ex.printStackTrace();
                }
            }
        });
    }
}
