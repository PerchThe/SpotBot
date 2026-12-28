package com.olziedev.spotbot.server.ticket;

import com.olziedev.spotbot.SpotBot;
import com.olziedev.spotbot.utils.Configuration;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Random;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

public class TicketTranscript {
    private final Ticket ticket;
    private final long id;
    private final String path;

    public TicketTranscript(Ticket ticket) {
        this.ticket = ticket;
        Random random = new Random();
        this.id = (long) random.nextInt(Integer.MAX_VALUE) * random.nextInt(Integer.MAX_VALUE) + 10000000L;
        this.path = Configuration.getConfig().getString("settings.ticket.url") + "/" + ticket.getUserID() + "/" + id + ".html";
    }

    public void createTranscript(Consumer<String> callback) {
        SpotBot.getExecutor().submit(() -> {
            Process process = null;
            try {
                String fileName = this.id + ".html";
                File dir = new File(SpotBot.getDataFolder(), "transcripts");
                String rawToken = SpotBot.getJDA().getToken();
                String token = rawToken.startsWith("Bot ") ? rawToken.substring(4) : rawToken;

                ProcessBuilder pb = new ProcessBuilder(
                        "/usr/bin/dotnet",
                        "DiscordChatExporter.Cli.dll",
                        "export",
                        "--token", token,
                        "--channel", String.valueOf(this.ticket.getID()),
                        "--output", fileName
                );
                pb.directory(dir);
                pb.redirectErrorStream(true);
                process = pb.start();

                boolean exported = false;
                try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream()))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        SpotBot.getLogger().info("Transcript log: " + line);
                        if (line.contains("Export failed") || line.contains("Exported failed")) {
                            if (callback != null) callback.accept(null);
                            return;
                        }
                        if (line.contains("Successfully exported")) {
                            exported = true;
                            break;
                        }
                    }
                }

                process.waitFor(2, TimeUnit.MINUTES);
                File exportedFile = new File(dir, fileName);
                if (!exported && !exportedFile.exists()) {
                    if (callback != null) callback.accept(null);
                    return;
                }

                File localFile = new File(Configuration.getConfig().getString("settings.ticket.local-html") + "/" + ticket.getUserID() + "/" + fileName);
                if (!localFile.getParentFile().exists()) {
                    localFile.getParentFile().mkdirs();
                }
                if (exportedFile.exists()) {
                    try {
                        Files.move(exportedFile.toPath(), localFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
                    } catch (Exception moveEx) {
                        if (!exportedFile.renameTo(localFile)) {
                            Files.copy(exportedFile.toPath(), localFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
                            exportedFile.delete();
                        }
                    }
                }

                if (callback != null) callback.accept(this.path);
            } catch (Exception ex) {
                ex.printStackTrace();
                if (callback != null) callback.accept(null);
            } finally {
                if (process != null && process.isAlive()) {
                    process.destroyForcibly();
                }
            }
        });
    }
}
