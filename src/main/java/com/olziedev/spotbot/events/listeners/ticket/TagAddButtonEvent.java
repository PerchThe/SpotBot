package com.olziedev.spotbot.events.listeners.ticket;

import com.olziedev.spotbot.SpotBot;
import com.olziedev.spotbot.events.SpotEvent;
import com.olziedev.spotbot.managers.DatabaseManager;
import com.olziedev.spotbot.utils.Configuration;
import com.olziedev.spotbot.utils.PterodactylTagService;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.entities.ISnowflake;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.events.interaction.ButtonClickEvent;
import net.dv8tion.jda.api.interactions.components.ActionRow;
import net.dv8tion.jda.api.interactions.components.Button;
import org.jetbrains.annotations.NotNull;

import java.awt.Color;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public class TagAddButtonEvent extends SpotEvent {

    public TagAddButtonEvent(JDA jda, DatabaseManager manager) {
        super(jda, manager);
    }

    @Override
    public void onButtonClick(@NotNull ButtonClickEvent event) {
        String componentId = event.getComponentId();
        if (!componentId.startsWith(PterodactylTagService.BUTTON_PREFIX)) return;

        Member member = event.getMember();
        if (member == null || !isStaff(member)) {
            event.reply("Only staff members can add tags to the server.").setEphemeral(true).queue();
            return;
        }

        if (!PterodactylTagService.isConfigured()) {
            event.reply("Bloom/Pterodactyl API is not configured in `SpotBot/config.yml`.").setEphemeral(true).queue();
            return;
        }

        String pendingId = componentId.substring(PterodactylTagService.BUTTON_PREFIX.length());
        PterodactylTagService.PendingTag pending = PterodactylTagService.getPending(pendingId);
        if (pending == null) {
            event.reply("This tag preview has expired — re-post the tag in this channel to generate a fresh button.").setEphemeral(true).queue();
            return;
        }

        event.deferReply(false).queue(hook -> SpotBot.getExecutor().submit(() -> {
            try {
                PterodactylTagService.AddResult result = PterodactylTagService.addCustomTag(pending.ign, pending.rawTag);
                PterodactylTagService.removePending(pendingId);

                // Disable button on the preview message so it isn't clicked twice
                event.getMessage()
                        .editMessageComponents(ActionRow.of(Button.success(componentId, "Added to Server").asDisabled()))
                        .queue(null, err -> {});

                EmbedBuilder done = new EmbedBuilder()
                        .setTitle("Custom Tag Added to Server!")
                        .setDescription(
                                "**Player:** `" + result.ign + "`\n"
                                        + "**Permission:** `" + result.permission + "`\n"
                                        + "**Entry:** `custom.yml` -> `" + result.displayKey + "`\n"
                                        + "**Added by:** " + member.getAsMention() + "\n\n"
                                        + "PerchTags has been reloaded — they can equip it with `/tags`!"
                        )
                        .setColor(new Color(0x48AB76));
                hook.sendMessageEmbeds(done.build()).queue();
            } catch (Exception ex) {
                ex.printStackTrace();
                hook.sendMessage("Failed to add tag to server: `" + ex.getMessage() + "`").queue();
            }
        }));
    }

    private boolean isStaff(Member member) {
        if (member.hasPermission(Permission.ADMINISTRATOR)) return true;

        Set<String> allowedRoles = new HashSet<>();
        for (String key : Configuration.getConfig().getSection("settings.ticket.categories").singleLayerKeySet()) {
            List<String> viewRoles = Configuration.getConfig().getStringList("settings.ticket.categories." + key + ".view-roles");
            List<String> pingRoles = Configuration.getConfig().getStringList("settings.ticket.categories." + key + ".pinged-roles");
            if (viewRoles != null) allowedRoles.addAll(viewRoles);
            if (pingRoles != null) allowedRoles.addAll(pingRoles);
        }
        return member.getRoles().stream()
                .map(ISnowflake::getId)
                .anyMatch(allowedRoles::contains);
    }
}
