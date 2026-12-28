package com.olziedev.spotbot.commands.staff.timeout;

import com.olziedev.olziecommand.framework.api.slash.SlashCommand;
import com.olziedev.olziecommand.framework.executor.SlashExecutor;
import com.olziedev.spotbot.logs.ActionLog;
import com.olziedev.spotbot.message.SpotMessage;
import com.olziedev.spotbot.server.punishment.PunishmentCreator;
import com.olziedev.spotbot.server.punishment.PunishmentType;
import com.olziedev.spotbot.utils.Configuration;
import com.olziedev.spotbot.utils.Utils;
import de.leonhard.storage.sections.FlatFileSection;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.interactions.commands.OptionMapping;
import net.dv8tion.jda.api.interactions.commands.OptionType;
import net.dv8tion.jda.api.interactions.commands.build.OptionData;

import java.awt.*;

public class TimeoutCommand extends SlashCommand {

    private static final FlatFileSection commands = Configuration.getCommands().getSection("timeout-command");

    public TimeoutCommand() {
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
        OptionMapping userOpt = cmd.getOption("user");
        Member member = userOpt == null ? null : userOpt.getAsMember();
        if (member == null) {
            new SpotMessage(Configuration.getLang().getSection("lang.member-not-found"), cmd).sendMessage().queue();
            return;
        }
        OptionMapping time = cmd.getOption("time");
        Long parsedTime = time == null ? null : Utils.parseShortTime(time.getAsString());
        new PunishmentCreator(PunishmentType.MUTE, parsedTime == null || parsedTime <= 0 ? null : parsedTime, cmd.getOption("reason") == null ? null : cmd.getOption("reason").getAsString())
                .create(member.getIdLong(), cmd, false, ban -> {
                    new ActionLog(member, cmd.getMember(), "● Action: **Member Muted**\n● Reason: **" + (ban.getReason() == null ? "N/A" : ban.getReason()) + "**\n Time: **" + (ban.getTimeFor() == null ? "Forever" : Utils.formatTime(ban.getTimeFor())) + "**", Color.ORANGE);
                    SpotMessage spotMessage = new SpotMessage(Configuration.getLang().getSection("lang.punishment-created" + (ban.getTimeFor() == null ? "" : "-time") + (ban.getReason() == null ? "" : "-reason")), cmd);
                    spotMessage.replaceOptions("%member%", member.getAsMention());
                    spotMessage.replaceOptions("%punishment%", ban.getPunishmentType().getOtherName().toLowerCase());
                    spotMessage.replaceOptions("%reason%", ban.getReason() == null ? "N/A" : ban.getReason());
                    spotMessage.replaceOptions("%time%", ban.getTimeFor() == null ? "N/A" : Utils.formatTime(ban.getTimeFor()));
                    spotMessage.sendMessage().queue();
                });
    }
}
