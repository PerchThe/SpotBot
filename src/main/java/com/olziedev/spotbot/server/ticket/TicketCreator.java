package com.olziedev.spotbot.server.ticket;

import com.olziedev.olziecomponent.OlzieComponent;
import com.olziedev.spotbot.SpotBot;
import com.olziedev.spotbot.managers.DatabaseManager;
import com.olziedev.spotbot.message.SpotMessage;
import com.olziedev.spotbot.utils.Configuration;
import com.olziedev.spotbot.utils.IgnValidator;
import com.olziedev.spotbot.utils.MinecraftTagRenderer;
import com.olziedev.spotbot.utils.PterodactylTagService;
import de.leonhard.storage.sections.FlatFileSection;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.entities.Emoji;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.TextChannel;
import net.dv8tion.jda.api.events.message.guild.GuildMessageReceivedEvent;
import net.dv8tion.jda.api.interactions.components.ActionRow;
import net.dv8tion.jda.api.interactions.components.Button;
import net.dv8tion.jda.api.interactions.components.selections.SelectionMenu;
import net.dv8tion.jda.api.requests.restaction.ChannelAction;
import net.dv8tion.jda.api.requests.restaction.MessageAction;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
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

            Ticket ticket = manager.getTickets(member.getIdLong()).stream().filter(x -> x.getCategory().equals(category)).findFirst().orElse(null);
            event.getMessage().editMessage(event.getMessage()).setActionRows(ActionRow.of(event.getSelectionMenu())).queue();
            if (ticket != null) {
                return section.getString("ticket-exists").replace("%channel%", ticket.getTextChannel().getAsMention());
            }

            ChannelAction<TextChannel> channelCreate = jda.getCategoryById(category.getCategoryID())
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
                    channel.getHistory().retrievePast(100).queue(messages -> channel.deleteMessages(messages).queue(done -> {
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
                        for (int i = 0; i < category.getQuestions().size(); i++) {
                            String answer = answers.get(i).getContentRaw();
                            String question = category.getQuestions().get(i);
                            questionsAnswers.append(answerEntry.replace("%question%", question).replace("%answer%", answer));
                            if (detectedTag == null && MinecraftTagRenderer.containsMinecraftFormatting(answer)) {
                                List<String> blocks = MinecraftTagRenderer.extractTagBlocks(answer);
                                if (!blocks.isEmpty()) {
                                    detectedTag = blocks.get(0);
                                }
                            } else if (detectedTag == null && i == 0 && channel.getName().toLowerCase().startsWith("customtag-") && !answer.trim().isEmpty()) {
                                detectedTag = answer.trim();
                            }
                            if (question.toLowerCase().contains("in-game name") && !answer.trim().isEmpty()) {
                                IgnValidator.ValidationResult vr = IgnValidator.validate(answer.trim());
                                detectedIgn = vr.valid ? vr.canonicalName : answer.trim();
                            }
                        }
                        answersMessage.replaceOptions("%ping%", pings.toString().trim());
                        answersMessage.replaceOptions("%member%", member.getAsMention());
                        answersMessage.replaceOptions("%category%", category.getLabel());
                        if (answersMessage.hasEmbed()) {
                            answersMessage.getSpotEmbed().replaceOptions("%member%", member.getAsMention());
                            answersMessage.getSpotEmbed().replaceOptions("%category%", category.getLabel());
                            answersMessage.getSpotEmbed().replaceOptions("%questions_answers%", questionsAnswers.toString());
                        }
                        MessageAction action = answersMessage.sendMessage(channel).allowedMentions(Arrays.asList(Message.MentionType.values()));
                        for (Message answer : answers) {
                            for (Message.Attachment attachment : answer.getAttachments()) {
                                try {
                                    action = action.addFile(attachment.retrieveInputStream().get(), attachment.getFileName());
                                } catch (Exception ex) {
                                    ex.printStackTrace();
                                }
                            }
                        }
                        final String tagToRender = detectedTag;
                        final String ignForRender = detectedIgn;
                        action.queue(sent -> {
                            if (tagToRender != null) {
                                SpotBot.getExecutor().submit(() -> {
                                    try {
                                        byte[] png = MinecraftTagRenderer.renderTagPreview(tagToRender, ignForRender);
                                        EmbedBuilder preview = new EmbedBuilder()
                                                .setTitle("Minecraft Tag Preview")
                                                .setDescription("Here's how your tag will look in Minecraft! This is your last chance to tweak anything, changes afterhand are not done!")
                                                .setColor(new java.awt.Color(0x7DB597))
                                                .setImage("attachment://tag-preview.png");
                                        MessageAction previewAction = channel.sendMessageEmbeds(preview.build())
                                                .addFile(png, "tag-preview.png");
                                        if (channel.getName().toLowerCase().startsWith("customtag-") && PterodactylTagService.isConfigured()) {
                                            String pendingId = PterodactylTagService.registerPending(tagToRender, ignForRender, channel.getIdLong());
                                            previewAction = previewAction.setActionRows(ActionRow.of(
                                                    Button.success(PterodactylTagService.BUTTON_PREFIX + pendingId, "Add Tag to Server (" + ignForRender + ")"),
                                                    Button.secondary(PterodactylTagService.BUTTON_SET_IGN_PREFIX + pendingId, "Set IGN")
                                            ));
                                        }
                                        previewAction.queue();
                                    } catch (Exception ex) {
                                        ex.printStackTrace();
                                    }
                                });
                            }
                        });
                    }));
                }));
            });
            return section.getString("reply-message").replace("%channel%", channel.getAsMention());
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
        SpotBot.getEventWaiter().waitEvent(GuildMessageReceivedEvent.class, condition ->
                condition.getChannel().getIdLong() == channel.getIdLong() && condition.getAuthor().getIdLong() == member.getIdLong(), event -> {
            String msg = event.getMessage().getContentRaw();
            if (msg.equalsIgnoreCase("cancel")) {
                ACTIVE_SETUP_CHANNELS.remove(channel.getIdLong());
                SpotBot.getDatabaseManager().getTicket(channel).deleteTicket();
                channel.delete().queue();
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
            SpotBot.getDatabaseManager().getTicket(channel).deleteTicket();
            channel.delete().queue();
        });
    }

    private void waitForAnswer(TextChannel channel, Member member, List<String> questions, int position, List<Message> answers, Consumer<List<Message>> consumer) {
        SpotBot.getEventWaiter().waitEvent(GuildMessageReceivedEvent.class, condition ->
                condition.getChannel().getIdLong() == channel.getIdLong() && condition.getAuthor().getIdLong() == member.getIdLong(), event -> {
            String msg = event.getMessage().getContentRaw();
            if (msg.equalsIgnoreCase("cancel")) {
                ACTIVE_SETUP_CHANNELS.remove(channel.getIdLong());
                SpotBot.getDatabaseManager().getTicket(channel).deleteTicket();
                channel.delete().queue();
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
            SpotBot.getDatabaseManager().getTicket(channel).deleteTicket();
            channel.delete().queue();
        });
    }

    private void createTicket(DatabaseManager manager, TicketCategory category, TextChannel channel, Member member) {
        try {
            Connection con = manager.getConnection();
            PreparedStatement ps = con.prepareStatement("INSERT INTO spot_tickets(id, owner_id, category) VALUES(?, ?, ?)");
            ps.setLong(1, channel.getIdLong());
            ps.setLong(2, member.getIdLong());
            ps.setString(3, category.getKey());
//            ps.setLong(4, x.getIdLong());
            ps.executeUpdate();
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
}
