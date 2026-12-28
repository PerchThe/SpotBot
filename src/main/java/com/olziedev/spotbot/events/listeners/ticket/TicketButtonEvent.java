package com.olziedev.spotbot.events.listeners.ticket;

import com.olziedev.spotbot.events.SpotEvent;
import com.olziedev.spotbot.managers.DatabaseManager;
import com.olziedev.spotbot.message.SpotMessage;
import com.olziedev.spotbot.server.ticket.Ticket;
import com.olziedev.spotbot.server.ticket.TicketCategory;
import com.olziedev.spotbot.utils.Configuration;
import com.olziedev.spotbot.utils.Utils;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.events.interaction.ButtonClickEvent;
import net.dv8tion.jda.api.interactions.components.ActionRow;
import net.dv8tion.jda.api.interactions.components.Button;

import java.util.List;
import java.util.function.Predicate;
import java.util.stream.Collectors;

public class TicketButtonEvent extends SpotEvent {

    public TicketButtonEvent(JDA jda, DatabaseManager manager) {
        super(jda, manager);
    }

    @Override
    public void onButtonClick(ButtonClickEvent event) {
        Ticket ticket = manager.getTicket(event.getTextChannel());
        Button button = event.getButton();
        if (button == null || button.getId() == null || !button.getId().startsWith("ticket_") || ticket == null)
            return;

        TicketCategory category = ticket.getCategory();
        if (category == null) return;

        MessageEmbed embed = event.getMessage().getEmbeds().isEmpty() ? null : event.getMessage().getEmbeds().get(0);
        switch (button.getId().replace("ticket_", "")) {
            case "confirm_yes":
                this.disableButtons(event, embed, null, null);
                ticket.close(event.getMember(), event.getMessage().getTimeCreated().toInstant().getEpochSecond());
                return;
            case "confirm_no":
                SpotMessage confirmMessage = new SpotMessage(Configuration.getConfig().getSection("settings.ticket.categories." + category.getKey() + ".ticket-confirmation-cancel-message"), null);
                if (confirmMessage.hasEmbed() && event.getMember() != null) {
                    confirmMessage.getSpotEmbed().replaceOptions("%member%", event.getMember().getAsMention());
                }
                // Acknowledge the button interaction once (disabling buttons) and then send the cancel message to the channel.
                this.disableButtons(event, embed, null, () -> confirmMessage.sendMessage(event.getTextChannel()).queue(null, err -> {}));
        }
    }

    private void disableButtons(ButtonClickEvent event, MessageEmbed eb, Predicate<Button> button, Runnable afterAck) {
        List<Button> updatedButtons = event.getMessage().getButtons().stream()
                .map(x -> {
                    Button clamped = x.withLabel(Utils.clampButtonLabel(x.getLabel()));
                    return (button == null || button.test(clamped)) ? clamped.asDisabled() : clamped;
                })
                .collect(Collectors.toList());

        if (eb != null) {
            if (updatedButtons.isEmpty()) {
                event.editMessageEmbeds(eb).queue(
                        m -> { if (afterAck != null) afterAck.run(); },
                        err -> { if (afterAck != null) afterAck.run(); }
                );
            } else {
                event.editMessageEmbeds(eb).setActionRow(updatedButtons).queue(
                        m -> { if (afterAck != null) afterAck.run(); },
                        err -> { if (afterAck != null) afterAck.run(); }
                );
            }
        } else {
            event.editComponents(updatedButtons.isEmpty() ? java.util.Collections.emptyList() : java.util.Collections.singletonList(ActionRow.of(updatedButtons))).queue(
                    m -> { if (afterAck != null) afterAck.run(); },
                    err -> { if (afterAck != null) afterAck.run(); }
            );
        }
    }
}
