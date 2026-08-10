package com.olziedev.spotbot.commands.staff;

import com.olziedev.olziecommand.framework.api.slash.SlashCommand;
import com.olziedev.olziecommand.framework.executor.SlashExecutor;
import com.olziedev.spotbot.message.SpotMessage;
import com.olziedev.spotbot.server.ticket.TicketArchive;
import com.olziedev.spotbot.server.ticket.TicketLeaderboard;
import com.olziedev.spotbot.utils.Configuration;
import de.leonhard.storage.sections.FlatFileSection;
import net.dv8tion.jda.api.interactions.InteractionHook;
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
import java.util.stream.Collectors;

/**
 * Ranks users by how many tickets they have opened, either overall or within one ticket type.
 */
public class TicketLeaderboardCommand extends SlashCommand {

    private static final FlatFileSection commands = Configuration.getCommands().getSection("ticketleaderboard-command");
    private static final int USERS_PER_PAGE = 10;
    private static final int BREAKDOWN_TYPES = 3;
    private static final int MAX_TRACKED_PAGES = 200;
    private static final long PAGE_EXPIRY = TimeUnit.HOURS.toMillis(1);

    public static final Map<Long, PageData> pages = Collections.synchronizedMap(new LinkedHashMap<Long, PageData>(16, 0.75f, false) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Long, PageData> eldest) {
            return this.size() > MAX_TRACKED_PAGES || System.currentTimeMillis() - eldest.getValue().created > PAGE_EXPIRY;
        }
    });

    public TicketLeaderboardCommand() {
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
        OptionMapping typeOption = cmd.getOption("type");
        String type = typeOption == null ? null : typeOption.getAsString().trim().toLowerCase();

        // Scanning every transcript can outrun Discord's 3 second reply window on a cold cache.
        cmd.getEvent().deferReply().queue();
        InteractionHook hook = cmd.getEvent().getHook();

        TicketLeaderboard.get(board -> {
            List<TicketLeaderboard.Entry> entries = type == null || type.isEmpty() ? board.getOverall() : board.getByType(type);
            if (entries.isEmpty()) {
                SpotMessage empty = new SpotMessage(Configuration.getLang().getSection("lang.no-leaderboard-data"), null);
                empty.replaceOptions("%type%", type == null || type.isEmpty() ? "all types" : TicketArchive.getDisplayName(type));
                empty.sendMessage(hook).queue();
                return;
            }
            int total = type == null || type.isEmpty() ? board.getTotalTickets() : board.getTypeTotal(type);
            sendMessage(null, new PageData(1, entries, type, total, entries.size()), hook);
        });
    }

    public static void sendMessage(ComponentInteraction interaction, PageData pageData, InteractionHook hook) {
        List<TicketLeaderboard.Entry> entries = pageData.entries;
        int pageCount = (int) Math.ceil((double) entries.size() / USERS_PER_PAGE);
        pageData.setPages(pageCount);

        int start = (pageData.currentPage - 1) * USERS_PER_PAGE;
        List<TicketLeaderboard.Entry> onPage = entries.subList(start, Math.min(start + USERS_PER_PAGE, entries.size()));

        boolean overall = pageData.type == null || pageData.type.isEmpty();
        StringBuilder builder = new StringBuilder();
        for (int i = 0; i < onPage.size(); i++) {
            TicketLeaderboard.Entry entry = onPage.get(i);
            builder.append("`#").append(start + i + 1).append("` <@").append(entry.getUserID()).append("> — **").append(entry.getCount()).append("**");

            // On the overall board, show what those tickets actually were.
            if (overall) {
                String breakdown = entry.getTopTypes(BREAKDOWN_TYPES).stream()
                        .map(x -> TicketArchive.getDisplayName(x.getKey()) + " " + x.getValue())
                        .collect(Collectors.joining(", "));
                if (!breakdown.isEmpty()) builder.append(" *(").append(breakdown).append(")*");
            }
            builder.append("\n");
        }

        SpotMessage spotMessage = new SpotMessage(Configuration.getLang().getSection("lang.ticket-leaderboard"), null);
        applyPlaceholders(spotMessage, pageData, builder.toString(), pageCount);

        Button previous = spotMessage.getButton("leaderboard_previous");
        Button next = spotMessage.getButton("leaderboard_next");
        ActionRow rowsList = null;
        if (previous != null && next != null) {
            if (pageData.currentPage == 1) previous = previous.asDisabled();
            if (pageData.currentPage == pageCount) next = next.asDisabled();
            rowsList = ActionRow.of(previous, next);
        }
        spotMessage.getButtons().clear();

        if (hook != null) {
            if (rowsList == null) {
                spotMessage.sendMessage(hook).queue(m -> pages.put(m.getIdLong(), pageData), f -> {});
                return;
            }
            spotMessage.sendMessage(hook).setActionRows(rowsList).queue(m -> pages.put(m.getIdLong(), pageData), f -> {});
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

    private static void applyPlaceholders(SpotMessage spotMessage, PageData pageData, String leaderboard, int pageCount) {
        String type = pageData.type == null || pageData.type.isEmpty() ? "all types" : TicketArchive.getDisplayName(pageData.type);
        spotMessage.replaceOptions("%leaderboard%", leaderboard);
        spotMessage.replaceOptions("%page%", String.valueOf(pageCount == 0 ? 0 : pageData.currentPage));
        spotMessage.replaceOptions("%pages%", String.valueOf(pageCount));
        spotMessage.replaceOptions("%type%", type);
        spotMessage.replaceOptions("%total%", String.valueOf(pageData.total));
        spotMessage.replaceOptions("%users%", String.valueOf(pageData.users));
        if (!spotMessage.hasEmbed()) return;

        spotMessage.getSpotEmbed().replaceOptions("%leaderboard%", leaderboard);
        spotMessage.getSpotEmbed().replaceOptions("%page%", String.valueOf(pageCount == 0 ? 0 : pageData.currentPage));
        spotMessage.getSpotEmbed().replaceOptions("%pages%", String.valueOf(pageCount));
        spotMessage.getSpotEmbed().replaceOptions("%type%", type);
        spotMessage.getSpotEmbed().replaceOptions("%total%", String.valueOf(pageData.total));
        spotMessage.getSpotEmbed().replaceOptions("%users%", String.valueOf(pageData.users));
    }

    public static class PageData {

        private int currentPage;
        private int pages;
        private final List<TicketLeaderboard.Entry> entries;
        private final String type;
        private final int total;
        private final int users;
        private final long created = System.currentTimeMillis();

        public PageData(int currentPage, List<TicketLeaderboard.Entry> entries, String type, int total, int users) {
            this.currentPage = currentPage;
            this.entries = entries;
            this.type = type;
            this.total = total;
            this.users = users;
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

        public String getType() {
            return this.type;
        }

        public void setCurrentPage(int currentPage) {
            this.currentPage = currentPage;
        }
    }
}