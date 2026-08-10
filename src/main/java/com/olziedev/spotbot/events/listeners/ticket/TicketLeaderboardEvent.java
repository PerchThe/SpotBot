package com.olziedev.spotbot.events.listeners.ticket;

import com.olziedev.spotbot.commands.staff.TicketLeaderboardCommand;
import com.olziedev.spotbot.events.SpotEvent;
import com.olziedev.spotbot.managers.DatabaseManager;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.events.interaction.ButtonClickEvent;
import net.dv8tion.jda.api.interactions.components.Button;
import org.jetbrains.annotations.NotNull;

/**
 * Handles the previous/next buttons on the /ticketleaderboard embed. The IDs use a "leaderboard_"
 * prefix to stay clear of the "ticket_" prefix {@link TicketButtonEvent} already claims.
 */
public class TicketLeaderboardEvent extends SpotEvent {

    public TicketLeaderboardEvent(JDA jda, DatabaseManager manager) {
        super(jda, manager);
    }

    @Override
    public void onButtonClick(@NotNull ButtonClickEvent event) {
        Button button = event.getButton();
        if (button == null || button.getId() == null || !button.getId().startsWith("leaderboard_")) return;

        TicketLeaderboardCommand.PageData pageData = TicketLeaderboardCommand.pages.get(event.getMessageIdLong());
        if (pageData == null) return;

        switch (button.getId()) {
            case "leaderboard_previous":
                pageData.setCurrentPage(Math.max(1, pageData.getCurrentPage() - 1));
                break;
            case "leaderboard_next":
                pageData.setCurrentPage(Math.min(pageData.getPages(), pageData.getCurrentPage() + 1));
                break;
            default:
                return;
        }
        TicketLeaderboardCommand.sendMessage(event, pageData, null);
    }
}