package com.olziedev.spotbot.events.listeners.ticket;

import com.olziedev.spotbot.SpotBot;
import com.olziedev.spotbot.events.SpotEvent;
import com.olziedev.spotbot.managers.DatabaseManager;
import com.olziedev.spotbot.utils.Configuration;
import com.olziedev.spotbot.utils.IgnValidator;
import com.olziedev.spotbot.utils.PterodactylTagService;
import com.olziedev.spotbot.utils.Utils;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.entities.ISnowflake;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.TextChannel;
import net.dv8tion.jda.api.events.interaction.ButtonClickEvent;
import net.dv8tion.jda.api.events.message.guild.GuildMessageReceivedEvent;
import net.dv8tion.jda.api.interactions.components.ActionRow;
import net.dv8tion.jda.api.interactions.components.Button;
import org.jetbrains.annotations.NotNull;

import java.awt.Color;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

public class TagAddButtonEvent extends SpotEvent {

    public TagAddButtonEvent(JDA jda, DatabaseManager manager) {
        super(jda, manager);
    }

    @Override
    public void onButtonClick(@NotNull ButtonClickEvent event) {
        String componentId = event.getComponentId();
        boolean isAdd = componentId.startsWith(PterodactylTagService.BUTTON_PREFIX);
        boolean isForceAdd = componentId.startsWith(PterodactylTagService.BUTTON_FORCE_PREFIX);
        boolean isSetIgn = componentId.startsWith(PterodactylTagService.BUTTON_SET_IGN_PREFIX);
        if (!isAdd && !isForceAdd && !isSetIgn) return;

        Member member = event.getMember();
        if (member == null || !isStaff(member)) {
            event.reply("Only staff members can manage server tags.").setEphemeral(true).queue();
            return;
        }

        if (!PterodactylTagService.isConfigured()) {
            event.reply("Bloom/Pterodactyl API is not configured in `SpotBot/config.yml`.").setEphemeral(true).queue();
            return;
        }

        String pendingId;
        if (isAdd) {
            pendingId = componentId.substring(PterodactylTagService.BUTTON_PREFIX.length());
        } else if (isForceAdd) {
            pendingId = componentId.substring(PterodactylTagService.BUTTON_FORCE_PREFIX.length());
        } else {
            pendingId = componentId.substring(PterodactylTagService.BUTTON_SET_IGN_PREFIX.length());
        }

        PterodactylTagService.PendingTag pending = PterodactylTagService.getPending(pendingId);
        if (pending == null) {
            event.reply("This tag preview has expired — re-post the tag in this channel to generate a fresh button.").setEphemeral(true).queue();
            return;
        }

        if (isSetIgn) {
            handleSetIgn(event, member, pendingId, pending);
            return;
        }

        if (PterodactylTagService.isOperationInProgress(pending.channelId, pending.ign)) {
            event.reply("A tag operation is already in progress for this ticket/player. Please wait for it to finish.")
                    .setEphemeral(true).queue();
            return;
        }

        final boolean requireVoucher = !isForceAdd;
        event.deferReply(false).queue(hook -> SpotBot.getExecutor().submit(() -> {
            try {
                PterodactylTagService.AddResult result = PterodactylTagService.upsertCustomTag(
                        pending.channelId, pending.ign, pending.rawTag, requireVoucher
                );
                PterodactylTagService.removePending(pendingId);

                String doneLabel = result.wasUpdate ? "Tag Updated!" : "Tag Added!";

                event.getMessage()
                        .editMessageComponents(ActionRow.of(Button.success(componentId, doneLabel).asDisabled()))
                        .queue(null, err -> {});

                String title = result.wasUpdate
                        ? "Custom Tag Updated!"
                        : "Custom Tag Added!";
                String body = result.wasUpdate
                        ? "Your custom tag has been updated on the server! Re-open **/tags** in-game to see the changes."
                        : "Your custom tag is now live on the server! You can equip it in-game using **/tags**.";
                if (result.warning != null) {
                    body += "\n\n**Staff Notice:** `custom.yml` was saved"
                            + (result.wasUpdate ? "" : " and the voucher was consumed")
                            + ", but a follow-up console command failed:\n`" + result.warning + "`";
                }

                EmbedBuilder done = new EmbedBuilder()
                        .setTitle(title)
                        .setDescription(body)
                        .setColor(result.warning == null ? new Color(0x48AB76) : new Color(0xFFAA00));
                hook.sendMessageEmbeds(done.build()).queue();
            } catch (PterodactylTagService.OperationInProgressException inProgressEx) {
                hook.sendMessage(inProgressEx.getMessage()).queue();
            } catch (PterodactylTagService.VoucherMissingException vex) {
                EmbedBuilder missing = new EmbedBuilder()
                        .setTitle("Custom Tag Voucher Not Found")
                        .setDescription(
                                "Couldn't find a **Custom Tag Voucher** in **" + pending.ign + "**'s inventory or ender chest.\n"
                                        + "Please put the voucher in your inventory or ender chest, then staff can click **Add Tag to Server** again!"
                        )
                        .setColor(new Color(0xFF5555));
                hook.sendMessageEmbeds(missing.build())
                        .addActionRow(Button.secondary(PterodactylTagService.BUTTON_FORCE_PREFIX + pendingId, "Staff Override (No Voucher)"))
                        .queue();
            } catch (PterodactylTagService.VoucherTimeoutException tex) {
                EmbedBuilder timeoutEmbed = new EmbedBuilder()
                        .setTitle("Voucher Verification Timed Out")
                        .setDescription(tex.getMessage())
                        .setColor(new Color(0xFFAA00));
                hook.sendMessageEmbeds(timeoutEmbed.build()).queue();
            } catch (Exception ex) {
                ex.printStackTrace();
                hook.sendMessage("Failed to update tag on server (no voucher was lost): `" + ex.getMessage() + "`").queue();
            }
        }));
    }

    private void handleSetIgn(ButtonClickEvent event, Member staff, String pendingId, PterodactylTagService.PendingTag pending) {
        TextChannel channel = event.getTextChannel();
        event.reply("Reply with the player's **Minecraft IGN** within 60 seconds (or type `cancel`).").setEphemeral(true).queue();

        SpotBot.getEventWaiter().waitEvent(
                GuildMessageReceivedEvent.class,
                e -> e.getChannel().getIdLong() == channel.getIdLong()
                        && e.getAuthor().getIdLong() == staff.getIdLong(),
                msgEvent -> {
                    String input = msgEvent.getMessage().getContentRaw().trim();
                    msgEvent.getMessage().delete().queue(null, err -> {});
                    if (input.equalsIgnoreCase("cancel")) return;

                    SpotBot.getExecutor().submit(() -> {
                        IgnValidator.ValidationResult check = IgnValidator.validate(input);
                        if (!check.valid) {
                            channel.sendMessage(check.errorMessage + " Click **Set IGN** again to retry.").queue();
                            return;
                        }
                        String newIgn = check.canonicalName;
                        PterodactylTagService.updatePendingIgn(pendingId, newIgn);
                        PterodactylTagService.TicketTagBinding binding = PterodactylTagService.getTicketTagBinding(pending.channelId);

                        Button mainBtn = (binding != null && binding.ign.equalsIgnoreCase(newIgn))
                                ? Button.primary(PterodactylTagService.BUTTON_PREFIX + pendingId,
                                        Utils.clampButtonLabel("Update Tag (" + newIgn + " • " + binding.displayKey + ")"))
                                : Button.success(PterodactylTagService.BUTTON_PREFIX + pendingId,
                                        Utils.clampButtonLabel("Add Tag to Server (" + newIgn + ")"));
                        Button ignBtn = Button.secondary(PterodactylTagService.BUTTON_SET_IGN_PREFIX + pendingId, "Set IGN");

                        event.getMessage().editMessageComponents(ActionRow.of(mainBtn, ignBtn)).queue(null, err -> {});
                    });
                },
                60, TimeUnit.SECONDS,
                () -> {}
        );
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
