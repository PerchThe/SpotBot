package com.olziedev.spotbot.events.listeners.ticket;

import com.olziedev.spotbot.SpotBot;
import com.olziedev.spotbot.events.SpotEvent;
import com.olziedev.spotbot.managers.DatabaseManager;
import com.olziedev.spotbot.server.ticket.Ticket;
import com.olziedev.spotbot.server.ticket.TicketCreator;
import com.olziedev.spotbot.utils.MinecraftTagRenderer;
import com.olziedev.spotbot.utils.PterodactylTagService;
import com.olziedev.spotbot.utils.Utils;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.entities.TextChannel;
import net.dv8tion.jda.api.events.message.guild.GuildMessageReceivedEvent;
import net.dv8tion.jda.api.interactions.components.ActionRow;
import net.dv8tion.jda.api.interactions.components.Button;
import net.dv8tion.jda.api.requests.restaction.MessageAction;
import org.jetbrains.annotations.NotNull;

import java.awt.Color;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class TagPreviewEvent extends SpotEvent {

    private static final Pattern IGN_PATTERN = Pattern.compile("(?is)in-game name\\??\\*\\*\\s*\\n\\s*([A-Za-z0-9_.]{2,20})");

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

        String fallbackName = event.getMember() != null
                ? event.getMember().getEffectiveName()
                : event.getAuthor().getName();

        SpotBot.getExecutor().submit(() -> {
            String ign = resolveTicketIgn(channel, fallbackName);
            int count = 0;
            for (String tag : tagBlocks) {
                if (count >= 3) break; // Safety cap per message
                try {
                    byte[] png = MinecraftTagRenderer.renderTagPreview(tag, ign);
                    String desc = "Here's how your tag will look in Minecraft! This is your last chance to tweak anything, changes afterhand are not done!";
                    String formattedCode = MinecraftTagRenderer.formatForDiscordCode(tag);
                    if (!formattedCode.isEmpty() && formattedCode.length() <= 1500) {
                        desc += "\n**Tag:** " + formattedCode;
                    }
                    EmbedBuilder embed = new EmbedBuilder()
                            .setTitle("Minecraft Tag Preview")
                            .setDescription(desc)
                            .setColor(new Color(0x7DB597))
                            .setImage("attachment://tag-preview.png");

                    MessageAction action = channel.sendMessageEmbeds(embed.build())
                            .addFile(png, "tag-preview.png");

                    if (isTagChannel && PterodactylTagService.isConfigured()) {
                        PterodactylTagService.TicketTagBinding binding = PterodactylTagService.getTicketTagBinding(channel.getIdLong());
                        String effectiveIgn = (binding != null) ? binding.ign : ign;
                        String pendingId = PterodactylTagService.registerPending(tag, effectiveIgn, channel.getIdLong());
                        Button mainBtn = (binding != null)
                                ? Button.primary(PterodactylTagService.BUTTON_PREFIX + pendingId,
                                        Utils.clampButtonLabel("Update Tag (" + binding.ign + " • " + binding.displayKey + ")"))
                                : Button.success(PterodactylTagService.BUTTON_PREFIX + pendingId,
                                        Utils.clampButtonLabel("Add Tag to Server (" + effectiveIgn + ")"));
                        Button ignBtn = Button.secondary(PterodactylTagService.BUTTON_SET_IGN_PREFIX + pendingId, "Set IGN");
                        action = action.setActionRows(ActionRow.of(mainBtn, ignBtn));
                    }

                    action.queue();
                    count++;
                } catch (Exception ex) {
                    ex.printStackTrace();
                }
            }
        });
    }

    private String resolveTicketIgn(TextChannel channel, String fallback) {
        try {
            List<Message> history = channel.getHistoryFromBeginning(10).complete().getRetrievedHistory();
            for (Message msg : history) {
                for (MessageEmbed embed : msg.getEmbeds()) {
                    String desc = embed.getDescription();
                    if (desc != null) {
                        Matcher m = IGN_PATTERN.matcher(desc);
                        if (m.find()) {
                            return m.group(1).trim();
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }
        String chName = channel.getName();
        if (chName.toLowerCase().startsWith("customtag-") && chName.length() > "customtag-".length()) {
            return chName.substring("customtag-".length());
        }
        return fallback;
    }
}
