package com.olziedev.spotbot.commands.staff;

import com.olziedev.olziecommand.framework.api.slash.SlashCommand;
import com.olziedev.olziecommand.framework.executor.SlashExecutor;
import com.olziedev.spotbot.message.SpotMessage;
import com.olziedev.spotbot.server.ticket.TicketArchive;
import com.olziedev.spotbot.utils.Configuration;
import de.leonhard.storage.sections.FlatFileSection;
import net.dv8tion.jda.api.entities.User;
import net.dv8tion.jda.api.interactions.InteractionHook;
import net.dv8tion.jda.api.interactions.commands.CommandInteraction;
import net.dv8tion.jda.api.interactions.commands.OptionMapping;
import net.dv8tion.jda.api.interactions.commands.OptionType;
import net.dv8tion.jda.api.interactions.commands.build.OptionData;
import net.dv8tion.jda.api.interactions.components.ActionRow;
import net.dv8tion.jda.api.interactions.components.Button;
import net.dv8tion.jda.api.interactions.components.ComponentInteraction;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * Lists every archived ticket transcript belonging to a user, with the ticket type read from each
 * transcript's HTML title. Optionally filtered to a single type.
 */
public class ViewTicketsCommand extends SlashCommand {

    private static final FlatFileSection commands = Configuration.getCommands().getSection("viewtickets-command");
    private static final int TICKETS_PER_PAGE = 10;
    private static final int MAX_TRACKED_PAGES = 200;
    private static final long PAGE_EXPIRY = TimeUnit.HOURS.toMillis(1);

    /**
     * Message ID -> the page currently shown on it. Bounded and time-limited so a long-running bot
     * doesn't accumulate page state for messages nobody is going to click again.
     */
    public static final Map<Long, PageData> pages = Collections.synchronizedMap(new LinkedHashMap<Long, PageData>(16, 0.75f, false) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Long, PageData> eldest) {
            return this.size() > MAX_TRACKED_PAGES || System.currentTimeMillis() - eldest.getValue().created > PAGE_EXPIRY;
        }
    });

    public ViewTicketsCommand() {
        super(commands.getString("command"));
        this.setDescription(commands.getString("description"));
        this.setRoles(commands.getStringList("roles").stream().map(Long::parseLong).toArray(Long[]::new));

        for (String option : commands.getSection("options").singleLayerKeySet()) {
            FlatFileSection options = commands.getSection("options." + option);
            this.addOption(new OptionData(options.getEnum("type", OptionType.class), options.getString("name"), options.getString("description"), options.getBoolean("required")) {{
                FlatFileSection choices = options.getSection("choices");
                if (choices != null) {
                    for (String choice : choices.singleLayerKeySet()) {
                        this.addChoice(choice, choices.getString(choice));
                    }
                }
            }});
        }
    }

    @Override
    public void onExecute(SlashExecutor cmd) {
        User user = cmd.getOption("user").getAsUser();
        if (user == null) {
            new SpotMessage(Configuration.getLang().getSection("lang.member-not-found"), cmd).sendMessage().queue();
            return;
        }
        OptionMapping typeOption = cmd.getOption("type");
        String type = typeOption == null ? null : typeOption.getAsString().trim().toLowerCase();

        List<TicketArchive> transcripts = TicketArchive.getTranscripts(user.getIdLong());
        if (type != null && !type.isEmpty()) {
            transcripts = transcripts.stream().filter(x -> x.getType().equalsIgnoreCase(type)).collect(Collectors.toList());
        }
        if (transcripts.isEmpty()) {
            SpotMessage spotMessage = new SpotMessage(Configuration.getLang().getSection("lang.no-tickets-found"), cmd);
            spotMessage.replaceOptions("%user%", user.getAsTag());
            if (spotMessage.hasEmbed()) spotMessage.getSpotEmbed().replaceOptions("%user%", user.getAsTag());
            spotMessage.sendMessage().queue();
            return;
        }
        sendMessage(null, new PageData(1, user.getIdLong(), user.getAsTag(), transcripts, type), cmd.getEvent());
    }

    public static void sendMessage(ComponentInteraction interaction, PageData pageData, CommandInteraction channel) {
        List<TicketArchive> transcripts = pageData.transcripts;
        int pageCount = (int) Math.ceil((double) transcripts.size() / TICKETS_PER_PAGE);
        pageData.setPages(pageCount);

        int start = (pageData.currentPage - 1) * TICKETS_PER_PAGE;
        List<TicketArchive> onPage = transcripts.subList(start, Math.min(start + TICKETS_PER_PAGE, transcripts.size()));

        StringBuilder builder = new StringBuilder();
        for (TicketArchive transcript : onPage) {
            String emoji = transcript.getEmoji();
            if (!emoji.isEmpty()) builder.append(emoji).append(" ");

            builder.append("**").append(transcript.getDisplayName()).append("**")
                    .append(" • <t:").append(transcript.getCreated() / 1000L).append(":d>")
                    .append(" • [transcript](").append(transcript.getURL()).append(")\n");
        }

        SpotMessage spotMessage = new SpotMessage(Configuration.getLang().getSection("lang.user-tickets"), null);
        applyPlaceholders(spotMessage, pageData, builder.toString(), pageCount, transcripts.size());

        Supplier<ActionRow> rows = () -> {
            Button previous = spotMessage.getButton("viewtickets_previous");
            Button next = spotMessage.getButton("viewtickets_next");
            if (previous == null || next == null) return null;

            // Disable back on the first page and next on the last, same as the suggestions pager.
            if (pageData.currentPage == 1) previous = previous.asDisabled();
            if (pageData.currentPage == pageCount) next = next.asDisabled();

            return ActionRow.of(previous, next);
        };
        ActionRow rowsList = rows.get();
        spotMessage.getButtons().clear();

        if (channel != null) {
            // The page has to be keyed by the *message* ID, since that is what a button click reports.
            Consumer<InteractionHook> msg = hook -> hook.retrieveOriginal().queue(m -> pages.put(m.getIdLong(), pageData), f -> {});
            if (rowsList == null) {
                spotMessage.sendMessage(channel).queue(msg);
                return;
            }
            spotMessage.sendMessage(channel).addActionRows(rowsList).queue(msg);
            return;
        }
        if (interaction == null) return;

        // Editing keeps the same message ID, so the existing map entry stays valid.
        if (rowsList == null) {
            spotMessage.editMessage(interaction).queue();
            return;
        }
        spotMessage.editMessage(interaction).setActionRows(rowsList).queue();
    }

    private static void applyPlaceholders(SpotMessage spotMessage, PageData pageData, String tickets, int pageCount, int total) {
        String type = pageData.type == null || pageData.type.isEmpty() ? "all" : pageData.type;
        spotMessage.replaceOptions("%tickets%", tickets);
        spotMessage.replaceOptions("%page%", String.valueOf(pageData.currentPage));
        spotMessage.replaceOptions("%pages%", String.valueOf(pageCount));
        spotMessage.replaceOptions("%user%", pageData.userTag);
        spotMessage.replaceOptions("%user-id%", String.valueOf(pageData.userID));
        spotMessage.replaceOptions("%total%", String.valueOf(total));
        spotMessage.replaceOptions("%type%", type);
        if (!spotMessage.hasEmbed()) return;

        spotMessage.getSpotEmbed().replaceOptions("%tickets%", tickets);
        spotMessage.getSpotEmbed().replaceOptions("%page%", String.valueOf(pageData.currentPage));
        spotMessage.getSpotEmbed().replaceOptions("%pages%", String.valueOf(pageCount));
        spotMessage.getSpotEmbed().replaceOptions("%user%", pageData.userTag);
        spotMessage.getSpotEmbed().replaceOptions("%user-id%", String.valueOf(pageData.userID));
        spotMessage.getSpotEmbed().replaceOptions("%total%", String.valueOf(total));
        spotMessage.getSpotEmbed().replaceOptions("%type%", type);
    }

    public static class PageData {

        private int currentPage;
        private int pages;
        private final long userID;
        private final String userTag;
        private final List<TicketArchive> transcripts;
        private final String type;
        private final long created = System.currentTimeMillis();

        public PageData(int currentPage, long userID, String userTag, List<TicketArchive> transcripts, String type) {
            this.currentPage = currentPage;
            this.userID = userID;
            this.userTag = userTag;
            this.transcripts = transcripts;
            this.type = type;
        }

        private void setPages(int pages) {
            this.pages = pages;
        }

        public int getCurrentPage() {
            return this.currentPage;
        }

        public int getPages() {
            return this.pages;
        }

        public long getUserID() {
            return this.userID;
        }

        public List<TicketArchive> getTranscripts() {
            return this.transcripts;
        }

        public String getType() {
            return this.type;
        }

        public void setCurrentPage(int currentPage) {
            this.currentPage = currentPage;
        }
    }
}