package com.olziedev.spotbot.events.listeners.ticket;

import com.olziedev.spotbot.commands.staff.ViewTicketsCommand;
import com.olziedev.spotbot.events.SpotEvent;
import com.olziedev.spotbot.managers.DatabaseManager;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.events.interaction.ButtonClickEvent;
import net.dv8tion.jda.api.interactions.components.Button;
import org.jetbrains.annotations.NotNull;

/**
 * Handles the previous/next buttons on the /viewtickets embed.
 * <p>
 * The button IDs deliberately use a "viewtickets_" prefix rather than "ticket_", which
 * {@link TicketButtonEvent} already claims for the close-confirmation buttons.
 */
public class ViewTicketsEvent extends SpotEvent {

    public ViewTicketsEvent(JDA jda, DatabaseManager manager) {
        super(jda, manager);
    }

    @Override
    public void onButtonClick(@NotNull ButtonClickEvent event) {
        Button button = event.getButton();
        if (button == null || button.getId() == null || !button.getId().startsWith("viewtickets_")) return;

        ViewTicketsCommand.PageData pageData = ViewTicketsCommand.pages.get(event.getMessageIdLong());
        if (pageData == null) return;

        switch (button.getId()) {
            case "viewtickets_previous":
                pageData.setCurrentPage(Math.max(1, pageData.getCurrentPage() - 1));
                break;
            case "viewtickets_next":
                pageData.setCurrentPage(Math.min(pageData.getPages(), pageData.getCurrentPage() + 1));
                break;
            default:
                return;
        }
        ViewTicketsCommand.sendMessage(event, pageData, null);
    }
}