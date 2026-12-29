package com.olziedev.spotbot.server.ticket;

import com.olziedev.olziecomponent.OlzieComponent;
import com.olziedev.spotbot.SpotBot;
import com.olziedev.spotbot.managers.DatabaseManager;
import com.olziedev.spotbot.message.SpotMessage;
import com.olziedev.spotbot.utils.Configuration;
import com.olziedev.spotbot.utils.IgnValidator;
import com.olziedev.spotbot.utils.MinecraftTagRenderer;
import com.olziedev.spotbot.utils.PterodactylTagService;
import com.olziedev.spotbot.utils.Utils;
import de.leonhard.storage.sections.FlatFileSection;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.entities.Category;
import net.dv8tion.jda.api.entities.Emoji;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.entities.TextChannel;
import net.dv8tion.jda.api.events.message.guild.GuildMessageReceivedEvent;
import net.dv8tion.jda.api.interactions.components.ActionRow;
import net.dv8tion.jda.api.interactions.components.Button;
import net.dv8tion.jda.api.interactions.components.selections.SelectionMenu;
import net.dv8tion.jda.api.requests.restaction.ChannelAction;
import net.dv8tion.jda.api.requests.restaction.MessageAction;

import java.awt.Color;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.sql.PreparedStatement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.stream.Collectors;

public class TicketCreator {

    private final static JDA jda = SpotBot.getJDA();
    private static final Set<Long> ACTIVE_SETUP_CHANNELS = ConcurrentHashMap.newKeySet();

    public static boolean isInQuestionSetup(long channelId) {
        return ACTIVE_SETUP_CHANNELS.contains(channelId);
    }

    private final long channelID;
    private final SpotMessage spotMessage;
    private final List<TicketCategory> categories;
    private final List<Permission> permissions;
    private String messageID;
    private final SelectionMenu selectionMenu;

    public TicketCreator(FlatFileSection section) {
        this.channelID = section.getLong("channel-id");
        this.messageID = Configuration.getStaticData().getString("ticket.message-id");
        this.spotMessage = new SpotMessage(section.getSection("message"), null);
        this.categories = new ArrayList<>();

        for (String key : section.getSection("categories").singleLayerKeySet()) {
            FlatFileSection category = section.getSection("categories." + key);
            this.categories.add(new TicketCategory(key, category.getLong("category-id"), category.getStringList("pinged-roles"), category.getStringList("view-roles"), category.getString("emoji"), category.getString("label"), category.getString("description"), category.getStringList("questions"), category.getString("channel-name")));
        }
        SelectionMenu.Builder menu = SelectionMenu.create("spotbot_ticket_category");
        for (TicketCategory category : this.categories) {
            menu.addOption(category.getLabel(), category.getLabel(), category.getDescription(), Emoji.fromMarkdown(category.getEmoji()));
        }
        menu.setRequiredRange(1, 1);
        menu.setPlaceholder(section.getString("dropdown-placeholder"));

        this.permissions = section.getStringList("permissions").stream().map(Permission::valueOf).collect(Collectors.toList());

        OlzieComponent olzieComponent = SpotBot.getOlzieComponent();
        DatabaseManager manager = SpotBot.getDatabaseManager();
        this.selectionMenu = olzieComponent.addSelectionMenu(menu.build(), (t, event) -> {
            Member member = event.getMember();
            TicketCategory category = this.categories.stream().filter(x -> x.getLabel().equals(event.getSelectedOptions().get(0).getLabel())).findFirst().orElse(null);
            if (category == null) return null;

            Ticket ticket = manager.getTickets(member.getIdLong()).stream()
                    .filter(x -> category.equals(x.getCategory()))
                    .findFirst()
                    .orElse(null);
            event.getMessage().editMessage(event.getMessage()).setActionRows(ActionRow.of(event.getSelectionMenu())).queue();
            if (ticket != null) {
                TextChannel existingChannel = ticket.getTextChannel();
                if (existingChannel == null) {
                    ticket.deleteTicket();
                } else {
                    String existsMsg = section.getString("ticket-exists");
                    if (existsMsg == null || existsMsg.isEmpty()) {
                        existsMsg = Configuration.getLang().getString("lang.ticket-open");
                    }
                    if (existsMsg == null || existsMsg.isEmpty()) {
                        existsMsg = "You already have a ticket open! %channel%";
                    }
                    return existsMsg.replace("%channel%", existingChannel.getAsMention());
                }
            }

            Category discordCategory = jda.getCategoryById(category.getCategoryID());
            if (discordCategory == null) {
                return "Could not create ticket: configured Discord category was not found.";
            }
            ChannelAction<TextChannel> channelCreate = discordCategory
                    .createTextChannel(category.getName().replace("%user%", member.getUser().getName()).replace("%tag%", member.getUser().getAsTag()))
                    .syncPermissionOverrides()
                    .addMemberPermissionOverride(member.getIdLong(), permissions, new ArrayList<>());
            for (long roleID : category.getViewIDs()) channelCreate = channelCreate.addRolePermissionOverride(roleID, permissions, new ArrayList<>());

            TextChannel channel = channelCreate.complete();
            SpotBot.getExecutor().submit(() -> {
                this.createTicket(manager, category, channel, member);

                SpotMessage ticketMessage = new SpotMessage(Configuration.getConfig().getSection("settings.ticket.categories." + category.getKey() + ".ticket-created-message"), null);
                ticketMessage.replaceOptions("%member%", member.getAsMention());
                ticketMessage.replaceOptions("%category%", category.getLabel());
                if (ticketMessage.hasEmbed()) {
                    ticketMessage.getSpotEmbed().replaceOptions("%member%", member.getAsMention());
                    ticketMessage.getSpotEmbed().replaceOptions("%category%", category.getLabel());
                }
                ACTIVE_SETUP_CHANNELS.add(channel.getIdLong());
                ticketMessage.sendMessage(channel).queue(m -> this.sendQuestionMessage(channel, member, category.getQuestions(), 0, new ArrayList<>(), answers -> {
                    ACTIVE_SETUP_CHANNELS.remove(channel.getIdLong());
                    channel.getHistory().retrievePast(100).queue(messages -> SpotBot.getExecutor().submit(() -> {
                        // 1. Download ALL user attachments BEFORE deleting any messages (otherwise Discord invalidates CDN URLs!)
                        final long MAX_UPLOAD_BYTES = 7_500_000L; // safe under Discord's 8/10MB bot limit
                        List<Message> chronological = new ArrayList<>(messages);
                        Collections.reverse(chronological);

                        Map<Long, Message.Attachment> uniqueAttachments = new LinkedHashMap<>();
                        Map<Long, Long> attachmentToMessageId = new HashMap<>();
                        for (Message histMsg : chronological) {
                            if (histMsg.getAuthor().isBot()) continue;
                            for (Message.Attachment att : histMsg.getAttachments()) {
                                uniqueAttachments.put(att.getIdLong(), att);
                                attachmentToMessageId.put(att.getIdLong(), histMsg.getIdLong());
                            }
                        }
                        for (Message ans : answers) {
                            for (Message.Attachment att : ans.getAttachments()) {
                                if (!uniqueAttachments.containsKey(att.getIdLong())) {
                                    uniqueAttachments.put(att.getIdLong(), att);
                                    attachmentToMessageId.put(att.getIdLong(), ans.getIdLong());
                                }
                            }
                        }

                        List<DownloadedAttachment> downloaded = new ArrayList<>();
                        Set<Long> preserveMessageIds = new HashSet<>();
                        Map<String, Integer> usedNames = new HashMap<>();

                        for (Map.Entry<Long, Message.Attachment> entry : uniqueAttachments.entrySet()) {
                            Message.Attachment att = entry.getValue();
                            long srcMsgId = attachmentToMessageId.getOrDefault(entry.getKey(), -1L);
                            if (att.getSize() > MAX_UPLOAD_BYTES) {
                                // Too large to re-upload safely; keep the original message intact so the media isn't lost
                                if (srcMsgId > 0) preserveMessageIds.add(srcMsgId);
                                continue;
                            }
                            try {
                                byte[] bytes = downloadAttachmentBytes(att);
                                if (bytes != null && bytes.length > 0 && bytes.length <= MAX_UPLOAD_BYTES) {
                                    String safeName = deduplicateFileName(att.getFileName(), usedNames);
                                    downloaded.add(new DownloadedAttachment(safeName, bytes, srcMsgId));
                                } else if (srcMsgId > 0) {
                                    preserveMessageIds.add(srcMsgId);
                                }
                            } catch (Exception ex) {
                                ex.printStackTrace();
                                if (srcMsgId > 0) preserveMessageIds.add(srcMsgId);
                            }
                        }

                        // 2. Build summary message & validate/split >4096-char answers BEFORE deleting any user messages!
                        //    Also runs Mojang IgnValidator HTTP I/O here on the executor thread (never on JDA gateway thread!).
                        StringBuilder pings = new StringBuilder();
                        boolean pingOpener = Configuration.getConfig().get("settings.ticket.ping-opener") == null
                                || Configuration.getConfig().getBoolean("settings.ticket.ping-opener");
                        if (pingOpener) {
                            pings.append(member.getAsMention()).append(" ");
                        }
                        category.getRoleIDs()
                                .stream()
                                .map(jda::getRoleById)
                                .filter(Objects::nonNull)
                                .forEach(x -> pings.append(x.getAsMention()).append(" "));

                        SpotMessage answersMessage = new SpotMessage(Configuration.getConfig().getSection("settings.ticket.categories." + category.getKey() + ".ticket-answers-message"), null);
                        StringBuilder questionsAnswers = new StringBuilder();
                        String answerEntry = Configuration.getConfig().getString("settings.ticket.categories." + category.getKey() + ".ticket-answers-entry");
                        String detectedTag = null;
                        String detectedIgn = member.getEffectiveName();
                        boolean isCustomTagChannel = channel.getName().toLowerCase().startsWith("customtag-");
                        for (int i = 0; i < category.getQuestions().size() && i < answers.size(); i++) {
                            Message ansMsg = answers.get(i);
                            String answer = ansMsg.getContentRaw();
                            if (answer.trim().isEmpty() && !ansMsg.getAttachments().isEmpty()) {
                                answer = "*(Attachment)*";
                            }
                            String question = category.getQuestions().get(i);
                            boolean isIgnQuestion = question.toLowerCase().contains("in-game name");
                            boolean isTagQuestion = !isIgnQuestion && !answer.equals("*(Attachment)*")
                                    && ((isCustomTagChannel && i == 0) || MinecraftTagRenderer.containsMinecraftFormatting(answer));

                            String displayAnswer = answer;
                            if (isTagQuestion) {
                                String sanitized = MinecraftTagRenderer.sanitizeTagString(answer);
                                if (!sanitized.isEmpty()) {
                                    displayAnswer = MinecraftTagRenderer.formatForDiscordCode(sanitized);
                                    if (detectedTag == null) {
                                        if (isCustomTagChannel && i == 0) {
                                            detectedTag = sanitized;
                                        } else {
                                            List<String> blocks = MinecraftTagRenderer.extractTagBlocks(answer);
                                            if (!blocks.isEmpty()) {
                                                detectedTag = blocks.get(0);
                                            }
                                        }
                                    }
                                }
                            }

                            questionsAnswers.append(answerEntry.replace("%question%", question).replace("%answer%", displayAnswer));
                            if (isIgnQuestion && !answer.trim().isEmpty()) {
                                IgnValidator.ValidationResult vr = IgnValidator.validate(answer.trim());
                                detectedIgn = vr.valid ? vr.canonicalName : answer.trim();
                            }
                        }

                        answersMessage.replaceOptions("%ping%", pings.toString().trim());
                        answersMessage.replaceOptions("%member%", member.getAsMention());
                        answersMessage.replaceOptions("%category%", category.getLabel());

                        List<MessageEmbed> overflowEmbeds = new ArrayList<>();
                        if (answersMessage.hasEmbed()) {
                            answersMessage.getSpotEmbed().replaceOptions("%member%", member.getAsMention());
                            answersMessage.getSpotEmbed().replaceOptions("%category%", category.getLabel());

                            MessageEmbed preEmbed = answersMessage.getSpotEmbed().build();
                            String templateDesc = preEmbed.getDescription() == null ? "" : preEmbed.getDescription();
                            int baseDescLen = templateDesc.replace("%questions_answers%", "").length();
                            int nonDescLen = preEmbed.getLength() - templateDesc.length();
                            int maxFirstQaLen = Math.max(200, Math.min(4000 - baseDescLen, 5800 - nonDescLen - baseDescLen));

                            String fullQa = questionsAnswers.toString();
                            if (fullQa.length() <= maxFirstQaLen) {
                                answersMessage.getSpotEmbed().replaceOptions("%questions_answers%", fullQa);
                            } else {
                                List<String> chunks = splitTextSafely(fullQa, maxFirstQaLen - 25, 3900);
                                String firstChunk = chunks.get(0) + "\n*(Continued below...)*";
                                answersMessage.getSpotEmbed().replaceOptions("%questions_answers%", firstChunk);
                                Color embedColor = preEmbed.getColor() != null ? preEmbed.getColor() : new Color(0xFCBA03);
                                for (int idx = 1; idx < chunks.size(); idx++) {
                                    overflowEmbeds.add(new EmbedBuilder()
                                            .setTitle("Ticket Answers (Continued " + idx + "/" + (chunks.size() - 1) + ")")
                                            .setDescription(chunks.get(idx))
                                            .setColor(embedColor)
                                            .build());
                                }
                            }
                        }

                        // 3. Post the summary (+ overflow embeds) AND re-upload downloaded attachments BEFORE deleting original setup messages!
                        try {
                            answersMessage.sendMessage(channel)
                                    .allowedMentions(Arrays.asList(Message.MentionType.values()))
                                    .complete();
                            for (MessageEmbed overflow : overflowEmbeds) {
                                channel.sendMessageEmbeds(overflow).complete();
                            }
                        } catch (Exception sendEx) {
                            sendEx.printStackTrace();
                            // Do NOT delete the user's original messages if posting the summary failed!
                            return;
                        }

                        if (!downloaded.isEmpty()) {
                            sendDownloadedAttachments(channel, downloaded, MAX_UPLOAD_BYTES, preserveMessageIds);
                        }

                        // 4. Only AFTER summary and attachments are safely posted, delete the old setup messages
                        List<Message> toDelete = new ArrayList<>();
                        for (Message histMsg : messages) {
                            if (!preserveMessageIds.contains(histMsg.getIdLong())) {
                                toDelete.add(histMsg);
                            }
                        }
                        if (toDelete.size() >= 2) {
                            channel.deleteMessages(toDelete).queue(null, err -> {});
                        } else if (toDelete.size() == 1) {
                            channel.deleteMessageById(toDelete.get(0).getIdLong()).queue(null, err -> {});
                        }

                        // 5. Render Minecraft tag preview if applicable
                        if (detectedTag != null) {
                            try {
                                byte[] png = MinecraftTagRenderer.renderTagPreview(detectedTag, detectedIgn);
                                String previewDesc = "Here's how your tag will look in Minecraft! This is your last chance to tweak anything, changes afterhand are not done!";
                                String previewCode = MinecraftTagRenderer.formatForDiscordCode(detectedTag);
                                if (!previewCode.isEmpty() && previewCode.length() <= 1500) {
                                    previewDesc += "\n**Tag:** " + previewCode;
                                }
                                EmbedBuilder preview = new EmbedBuilder()
                                        .setTitle("Minecraft Tag Preview")
                                        .setDescription(previewDesc)
                                        .setColor(new Color(0x7DB597))
                                        .setImage("attachment://tag-preview.png");
                                MessageAction previewAction = channel.sendMessageEmbeds(preview.build())
                                        .addFile(png, "tag-preview.png");
                                if (channel.getName().toLowerCase().startsWith("customtag-") && PterodactylTagService.isConfigured()) {
                                    String pendingId = PterodactylTagService.registerPending(detectedTag, detectedIgn, channel.getIdLong());
                                    previewAction = previewAction.setActionRows(ActionRow.of(
                                            Button.success(PterodactylTagService.BUTTON_PREFIX + pendingId, Utils.clampButtonLabel("Add Tag to Server (" + detectedIgn + ")")),
                                            Button.secondary(PterodactylTagService.BUTTON_SET_IGN_PREFIX + pendingId, "Set IGN")
                                    ));
                                }
                                previewAction.queue(null, Throwable::printStackTrace);
                            } catch (Exception ex) {
                                ex.printStackTrace();
                            }
                        }
                    }));
                }));
            });
            String replyMsg = section.getString("reply-message");
            return (replyMsg == null || replyMsg.isEmpty() ? "Created ticket! Check %channel% for the ticket." : replyMsg)
                    .replace("%channel%", channel.getAsMention());
        }, true, (Member) null).getComponent();
    }

    private void sendQuestionMessage(TextChannel channel, Member member, List<String> questions, int position, List<Message> answers, Consumer<List<Message>> consumer) {
        if (position >= questions.size()) {
            consumer.accept(answers);
            return;
        }
        SpotMessage spotMessage = new SpotMessage(Configuration.getConfig().getSection("settings.ticket.question"), null);
        spotMessage.replaceOptions("%question%", questions.get(position));
        if (spotMessage.hasEmbed()) {
            spotMessage.getSpotEmbed().replaceOptions("%question%", questions.get(position));
        }
        spotMessage.sendMessage(channel).queue();
        this.waitForAnswer(channel, member, questions, position, answers, consumer);
    }

    private void waitForAnswer(TextChannel channel, Member member, List<String> questions, int position, List<Message> answers, Consumer<List<Message>> consumer) {
        SpotBot.getEventWaiter().waitEvent(GuildMessageReceivedEvent.class, condition ->
                condition.getChannel().getIdLong() == channel.getIdLong() && condition.getAuthor().getIdLong() == member.getIdLong(), event -> {
            String msg = event.getMessage().getContentRaw();
            if (msg.equalsIgnoreCase("cancel")) {
                ACTIVE_SETUP_CHANNELS.remove(channel.getIdLong());
                Ticket t = SpotBot.getDatabaseManager().getTicket(channel);
                if (t != null) t.deleteTicket();
                channel.delete().queue(null, err -> {});
                return;
            }
            String currentQuestion = questions.get(position);
            if (currentQuestion.toLowerCase().contains("in-game name")) {
                SpotBot.getExecutor().submit(() -> {
                    IgnValidator.ValidationResult result = IgnValidator.validate(msg);
                    if (!result.valid) {
                        channel.sendMessage(result.errorMessage).queue(errMsg ->
                                this.waitForAnswer(channel, member, questions, position, answers, consumer));
                        return;
                    }
                    answers.add(event.getMessage());
                    this.sendQuestionMessage(channel, member, questions, position + 1, answers, consumer);
                });
                return;
            }
            answers.add(event.getMessage());
            this.sendQuestionMessage(channel, member, questions, position + 1, answers, consumer);
        }, 10, TimeUnit.MINUTES, () -> {
            ACTIVE_SETUP_CHANNELS.remove(channel.getIdLong());
            Ticket t = SpotBot.getDatabaseManager().getTicket(channel);
            if (t != null) t.deleteTicket();
            channel.delete().queue(null, err -> {});
        });
    }

    private void createTicket(DatabaseManager manager, TicketCategory category, TextChannel channel, Member member) {
        try {
            manager.execute(con -> {
                try (PreparedStatement ps = con.prepareStatement("INSERT INTO spot_tickets(id, owner_id, category) VALUES(?, ?, ?)")) {
                    ps.setLong(1, channel.getIdLong());
                    ps.setLong(2, member.getIdLong());
                    ps.setString(3, category.getKey());
                    ps.executeUpdate();
                }
            });
            Ticket ticket = new Ticket(channel.getIdLong());
            manager.addTicket(ticket);
        } catch (Exception ex) {
            ex.printStackTrace();
        }
    }

    public SpotMessage getSpotMessage() {
        return this.spotMessage;
    }

    public TextChannel getChannel() {
        return jda.getTextChannelById(this.channelID);
    }

    public void getMessage(Consumer<Message> callback) {
        if (this.messageID.isEmpty()) {
            callback.accept(null);
            return;
        }
        this.getChannel().retrieveMessageById(this.messageID).queue(callback, error -> callback.accept(null));
    }

    public List<TicketCategory> getCategories() {
        return this.categories;
    }

    public List<Permission> getPermissions() {
        return this.permissions;
    }

    public void setMessageID(String messageID) {
        this.messageID = messageID;
    }

    public SelectionMenu getSelectionMenu() {
        return this.selectionMenu;
    }

    private static class DownloadedAttachment {
        final String fileName;
        final byte[] data;
        final long sourceMessageId;

        DownloadedAttachment(String fileName, byte[] data, long sourceMessageId) {
            this.fileName = fileName;
            this.data = data;
            this.sourceMessageId = sourceMessageId;
        }
    }

    private static List<String> splitTextSafely(String text, int firstMaxLen, int subsequentMaxLen) {
        List<String> chunks = new ArrayList<>();
        int pos = 0;
        int len = text.length();
        while (pos < len) {
            int maxLen = chunks.isEmpty() ? Math.max(100, firstMaxLen) : Math.max(100, subsequentMaxLen);
            int end = Math.min(len, pos + maxLen);
            if (end < len) {
                int lastNewline = text.lastIndexOf('\n', end);
                if (lastNewline > pos + (maxLen / 3)) {
                    end = lastNewline + 1;
                }
            }
            chunks.add(text.substring(pos, end));
            pos = end;
        }
        return chunks;
    }

    private static byte[] downloadAttachmentBytes(Message.Attachment attachment) throws Exception {
        try (InputStream in = attachment.retrieveInputStream().get(30, TimeUnit.SECONDS);
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int read;
            while ((read = in.read(buf)) != -1) {
                out.write(buf, 0, read);
            }
            return out.toByteArray();
        }
    }

    private static String deduplicateFileName(String rawName, Map<String, Integer> usedNames) {
        String baseName = (rawName == null || rawName.trim().isEmpty()) ? "attachment.png" : rawName.trim();
        int count = usedNames.getOrDefault(baseName.toLowerCase(), 0) + 1;
        usedNames.put(baseName.toLowerCase(), count);
        if (count == 1) return baseName;
        int dot = baseName.lastIndexOf('.');
        if (dot > 0) {
            return baseName.substring(0, dot) + "_" + count + baseName.substring(dot);
        }
        return baseName + "_" + count;
    }

    private static void sendDownloadedAttachments(TextChannel channel, List<DownloadedAttachment> files, long maxBatchBytes, Set<Long> preserveMessageIds) {
        List<DownloadedAttachment> batch = new ArrayList<>();
        long batchBytes = 0L;
        for (DownloadedAttachment file : files) {
            if (!batch.isEmpty() && (batch.size() >= 10 || batchBytes + file.data.length > maxBatchBytes)) {
                sendAttachmentBatch(channel, new ArrayList<>(batch), preserveMessageIds);
                batch.clear();
                batchBytes = 0L;
            }
            batch.add(file);
            batchBytes += file.data.length;
        }
        if (!batch.isEmpty()) {
            sendAttachmentBatch(channel, batch, preserveMessageIds);
        }
    }

    private static void sendAttachmentBatch(TextChannel channel, List<DownloadedAttachment> batch, Set<Long> preserveMessageIds) {
        if (batch.isEmpty()) return;
        try {
            MessageAction action = channel.sendMessage("**Attachments:**");
            for (DownloadedAttachment file : batch) {
                action = action.addFile(file.data, file.fileName);
            }
            action.complete();
        } catch (Exception ex) {
            ex.printStackTrace();
            // Re-upload failed — preserve the original user messages so attachments are never lost!
            for (DownloadedAttachment file : batch) {
                if (file.sourceMessageId > 0) {
                    preserveMessageIds.add(file.sourceMessageId);
                }
            }
        }
    }
}
