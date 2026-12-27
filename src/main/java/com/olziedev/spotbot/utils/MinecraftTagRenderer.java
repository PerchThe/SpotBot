package com.olziedev.spotbot.utils;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

/**
 * Pure-pixel Minecraft chat & tag renderer.
 * Uses zero java.awt.Font / FreeType / Fontconfig calls so it works identically on Alpine Linux containers.
 * Renders ASCII with authentic Minecraft Mojangles pixel bitmaps, all Unicode (small-caps, math bold,
 * symbols, Braille, etc.) with GNU Unifont bitmaps (Minecraft's own Unicode fallback), and color emojis
 * via cached Twemoji PNGs.
 */
public final class MinecraftTagRenderer {

    private static final Pattern HEX_CODE_PATTERN = Pattern.compile("(?i)(?:[&\u00A7]#[0-9a-f]{6}|[&\u00A7]x(?:[&\u00A7][0-9a-f]){6})");
    private static final Pattern BARE_HEX_PATTERN = Pattern.compile("(?i)#[0-9a-f]{6}");
    private static final Pattern LEGACY_CODE_PATTERN = Pattern.compile("(?i)[&\u00A7][0-9a-fk-or]");

    private static final Map<Character, Color> LEGACY_COLORS;
    static {
        Map<Character, Color> m = new HashMap<>();
        m.put('0', new Color(0x000000));
        m.put('1', new Color(0x0000AA));
        m.put('2', new Color(0x00AA00));
        m.put('3', new Color(0x00AAAA));
        m.put('4', new Color(0xAA0000));
        m.put('5', new Color(0xAA00AA));
        m.put('6', new Color(0xFFAA00));
        m.put('7', new Color(0xAAAAAA));
        m.put('8', new Color(0x555555));
        m.put('9', new Color(0x5555FF));
        m.put('a', new Color(0x55FF55));
        m.put('b', new Color(0x55FFFF));
        m.put('c', new Color(0xFF5555));
        m.put('d', new Color(0xFF55FF));
        m.put('e', new Color(0xFFFF55));
        m.put('f', new Color(0xFFFFFF));
        LEGACY_COLORS = Collections.unmodifiableMap(m);
    }

    // Authentic Minecraft 8px-tall ASCII pixel font (each string row is 1px tall, '#' = lit pixel).
    private static final Map<Integer, String[]> MC_ASCII = new HashMap<>();
    static {
        putMc(' ', new String[]{"   ", "   ", "   ", "   ", "   ", "   ", "   ", "   "});
        putMc('!', new String[]{"#", "#", "#", "#", "#", " ", "#", " "});
        putMc('"', new String[]{"# #", "# #", "# #", "   ", "   ", "   ", "   ", "   "});
        putMc('#', new String[]{" # # ", "#####", " # # ", " # # ", "#####", " # # ", "     ", "     "});
        putMc('$', new String[]{"  #  ", " ####", "# #  ", " ### ", "  # #", "#### ", "  #  ", "     "});
        putMc('%', new String[]{"##  #", "## # ", "  #  ", " #   ", "# ## ", "  ## ", "     ", "     "});
        putMc('&', new String[]{" ##  ", "#  # ", " ##  ", "# ## ", "#  # ", "#  # ", " ## #", "     "});
        putMc('\'', new String[]{"#", "#", " ", " ", " ", " ", " ", " "});
        putMc('(', new String[]{"  #", " # ", "#  ", "#  ", "#  ", " # ", "  #", "   "});
        putMc(')', new String[]{"#  ", " # ", "  #", "  #", "  #", " # ", "#  ", "   "});
        putMc('*', new String[]{"     ", " # # ", " ### ", "#####", " ### ", " # # ", "     ", "     "});
        putMc('+', new String[]{"     ", "  #  ", "  #  ", "#####", "  #  ", "  #  ", "     ", "     "});
        putMc(',', new String[]{" ", " ", " ", " ", " ", "#", "#", "#"});
        putMc('-', new String[]{"     ", "     ", "     ", "#####", "     ", "     ", "     ", "     "});
        putMc('.', new String[]{" ", " ", " ", " ", " ", " ", "#", " "});
        putMc('/', new String[]{"    #", "   # ", "   # ", "  #  ", " #   ", " #   ", "#    ", "     "});
        putMc('0', new String[]{" ### ", "#  ##", "# # #", "# # #", "##  #", "#   #", " ### ", "     "});
        putMc('1', new String[]{"  #  ", " ##  ", "  #  ", "  #  ", "  #  ", "  #  ", "#####", "     "});
        putMc('2', new String[]{" ### ", "#   #", "    #", "  ## ", " #   ", "#    ", "#####", "     "});
        putMc('3', new String[]{" ### ", "#   #", "    #", "  ## ", "    #", "#   #", " ### ", "     "});
        putMc('4', new String[]{"   # ", "  ## ", " # # ", "#  # ", "#####", "   # ", "   # ", "     "});
        putMc('5', new String[]{"#####", "#    ", "#### ", "    #", "    #", "#   #", " ### ", "     "});
        putMc('6', new String[]{" ### ", "#    ", "#### ", "#   #", "#   #", "#   #", " ### ", "     "});
        putMc('7', new String[]{"#####", "#   #", "    #", "   # ", "  #  ", "  #  ", "  #  ", "     "});
        putMc('8', new String[]{" ### ", "#   #", "#   #", " ### ", "#   #", "#   #", " ### ", "     "});
        putMc('9', new String[]{" ### ", "#   #", "#   #", " ####", "    #", "   # ", " ##  ", "     "});
        putMc(':', new String[]{" ", " ", "#", " ", " ", "#", " ", " "});
        putMc(';', new String[]{" ", " ", "#", " ", " ", "#", "#", " "});
        putMc('<', new String[]{"   #", "  # ", " #  ", "#   ", " #  ", "  # ", "   #", "    "});
        putMc('=', new String[]{"     ", "     ", "#####", "     ", "#####", "     ", "     ", "     "});
        putMc('>', new String[]{"#   ", " #  ", "  # ", "   #", "  # ", " #  ", "#   ", "    "});
        putMc('?', new String[]{" ### ", "#   #", "    #", "  ## ", "  #  ", "     ", "  #  ", "     "});
        putMc('@', new String[]{" ### ", "#   #", "# ###", "# # #", "# ###", "#    ", " ####", "     "});
        putMc('A', new String[]{" ### ", "#   #", "#   #", "#####", "#   #", "#   #", "#   #", "     "});
        putMc('B', new String[]{"#### ", "#   #", "#   #", "#### ", "#   #", "#   #", "#### ", "     "});
        putMc('C', new String[]{" ### ", "#   #", "#    ", "#    ", "#    ", "#   #", " ### ", "     "});
        putMc('D', new String[]{"#### ", "#   #", "#   #", "#   #", "#   #", "#   #", "#### ", "     "});
        putMc('E', new String[]{"#####", "#    ", "#    ", "#### ", "#    ", "#    ", "#####", "     "});
        putMc('F', new String[]{"#####", "#    ", "#    ", "#### ", "#    ", "#    ", "#    ", "     "});
        putMc('G', new String[]{" ### ", "#   #", "#    ", "# ###", "#   #", "#   #", " ### ", "     "});
        putMc('H', new String[]{"#   #", "#   #", "#   #", "#####", "#   #", "#   #", "#   #", "     "});
        putMc('I', new String[]{"###", " # ", " # ", " # ", " # ", " # ", "###", "   "});
        putMc('J', new String[]{"  ###", "   # ", "   # ", "   # ", "#  # ", "#  # ", " ##  ", "     "});
        putMc('K', new String[]{"#   #", "#  # ", "# #  ", "##   ", "# #  ", "#  # ", "#   #", "     "});
        putMc('L', new String[]{"#    ", "#    ", "#    ", "#    ", "#    ", "#    ", "#####", "     "});
        putMc('M', new String[]{"#   #", "## ##", "# # #", "#   #", "#   #", "#   #", "#   #", "     "});
        putMc('N', new String[]{"#   #", "##  #", "# # #", "#  ##", "#   #", "#   #", "#   #", "     "});
        putMc('O', new String[]{" ### ", "#   #", "#   #", "#   #", "#   #", "#   #", " ### ", "     "});
        putMc('P', new String[]{"#### ", "#   #", "#   #", "#### ", "#    ", "#    ", "#    ", "     "});
        putMc('Q', new String[]{" ### ", "#   #", "#   #", "#   #", "# # #", "#  # ", " ## #", "     "});
        putMc('R', new String[]{"#### ", "#   #", "#   #", "#### ", "# #  ", "#  # ", "#   #", "     "});
        putMc('S', new String[]{" ### ", "#   #", "#    ", " ### ", "    #", "#   #", " ### ", "     "});
        putMc('T', new String[]{"#####", "  #  ", "  #  ", "  #  ", "  #  ", "  #  ", "  #  ", "     "});
        putMc('U', new String[]{"#   #", "#   #", "#   #", "#   #", "#   #", "#   #", " ### ", "     "});
        putMc('V', new String[]{"#   #", "#   #", "#   #", "#   #", "#   #", " # # ", "  #  ", "     "});
        putMc('W', new String[]{"#   #", "#   #", "#   #", "#   #", "# # #", "## ##", "#   #", "     "});
        putMc('X', new String[]{"#   #", "#   #", " # # ", "  #  ", " # # ", "#   #", "#   #", "     "});
        putMc('Y', new String[]{"#   #", "#   #", " # # ", "  #  ", "  #  ", "  #  ", "  #  ", "     "});
        putMc('Z', new String[]{"#####", "    #", "   # ", "  #  ", " #   ", "#    ", "#####", "     "});
        putMc('[', new String[]{"###", "#  ", "#  ", "#  ", "#  ", "#  ", "###", "   "});
        putMc('\\', new String[]{"#    ", " #   ", " #   ", "  #  ", "   # ", "   # ", "    #", "     "});
        putMc(']', new String[]{"###", "  #", "  #", "  #", "  #", "  #", "###", "   "});
        putMc('^', new String[]{"  #  ", " # # ", "#   #", "     ", "     ", "     ", "     ", "     "});
        putMc('_', new String[]{"     ", "     ", "     ", "     ", "     ", "     ", "     ", "#####"});
        putMc('`', new String[]{"# ", " #", "  ", "  ", "  ", "  ", "  ", "  "});
        putMc('a', new String[]{"     ", "     ", " ### ", "    #", " ####", "#   #", " ####", "     "});
        putMc('b', new String[]{"#    ", "#    ", "#### ", "#   #", "#   #", "#   #", "#### ", "     "});
        putMc('c', new String[]{"     ", "     ", " ### ", "#   #", "#    ", "#   #", " ### ", "     "});
        putMc('d', new String[]{"    #", "    #", " ####", "#   #", "#   #", "#   #", " ####", "     "});
        putMc('e', new String[]{"     ", "     ", " ### ", "#   #", "#####", "#    ", " ### ", "     "});
        putMc('f', new String[]{"  ##", " #  ", "####", " #  ", " #  ", " #  ", " #  ", "    "});
        putMc('g', new String[]{"     ", "     ", " ####", "#   #", "#   #", " ####", "    #", " ### "});
        putMc('h', new String[]{"#    ", "#    ", "#### ", "#   #", "#   #", "#   #", "#   #", "     "});
        putMc('i', new String[]{"#", " ", "#", "#", "#", "#", "#", " "});
        putMc('j', new String[]{"   #", "    ", "   #", "   #", "   #", "#  #", " ## ", "    "});
        putMc('k', new String[]{"#   ", "#   ", "#  #", "# # ", "##  ", "# # ", "#  #", "    "});
        putMc('l', new String[]{"##", " #", " #", " #", " #", " #", " #", "  "});
        putMc('m', new String[]{"     ", "     ", "## # ", "# # #", "# # #", "# # #", "#   #", "     "});
        putMc('n', new String[]{"     ", "     ", "#### ", "#   #", "#   #", "#   #", "#   #", "     "});
        putMc('o', new String[]{"     ", "     ", " ### ", "#   #", "#   #", "#   #", " ### ", "     "});
        putMc('p', new String[]{"     ", "     ", "#### ", "#   #", "#   #", "#### ", "#    ", "#    "});
        putMc('q', new String[]{"     ", "     ", " ####", "#   #", "#   #", " ####", "    #", "    #"});
        putMc('r', new String[]{"     ", "     ", "# ## ", "##  #", "#    ", "#    ", "#    ", "     "});
        putMc('s', new String[]{"     ", "     ", " ####", "#    ", " ### ", "    #", "#### ", "     "});
        putMc('t', new String[]{" #  ", " #  ", "####", " #  ", " #  ", " #  ", "  ##", "    "});
        putMc('u', new String[]{"     ", "     ", "#   #", "#   #", "#   #", "#   #", " ####", "     "});
        putMc('v', new String[]{"     ", "     ", "#   #", "#   #", "#   #", " # # ", "  #  ", "     "});
        putMc('w', new String[]{"     ", "     ", "#   #", "#   #", "# # #", "# # #", " # # ", "     "});
        putMc('x', new String[]{"     ", "     ", "#   #", " # # ", "  #  ", " # # ", "#   #", "     "});
        putMc('y', new String[]{"     ", "     ", "#   #", "#   #", "#   #", " ####", "    #", " ### "});
        putMc('z', new String[]{"     ", "     ", "#####", "   # ", "  #  ", " #   ", "#####", "     "});
        putMc('{', new String[]{"  ##", " #  ", " #  ", "#   ", " #  ", " #  ", "  ##", "    "});
        putMc('|', new String[]{"#", "#", "#", "#", "#", "#", "#", " "});
        putMc('}', new String[]{"##  ", "  # ", "  # ", "   #", "  # ", "  # ", "##  ", "    "});
        putMc('~', new String[]{"     ", "     ", " #  #", "# ## ", "     ", "     ", "     ", "     "});

        // Authentic Minecraft 5px-tall Mojangles small-caps (matches Minecraft's nonlatin_european.png)
        putMc('\u1D00', new String[]{"     ", "     ", " ### ", "#   #", "#####", "#   #", "#   #", "     "}); // ᴀ
        putMc('\u0299', new String[]{"     ", "     ", "#### ", "#   #", "#### ", "#   #", "#### ", "     "}); // ʙ
        putMc('\u1D04', new String[]{"     ", "     ", " ####", "#    ", "#    ", "#    ", " ####", "     "}); // ᴄ
        putMc('\u1D05', new String[]{"     ", "     ", "#### ", "#   #", "#   #", "#   #", "#### ", "     "}); // ᴅ
        putMc('\u1D07', new String[]{"     ", "     ", "#####", "#    ", "#### ", "#    ", "#####", "     "}); // ᴇ
        putMc('\uA730', new String[]{"     ", "     ", "#####", "#    ", "#### ", "#    ", "#    ", "     "}); // ꜰ
        putMc('\u0262', new String[]{"     ", "     ", " ####", "#    ", "#  ##", "#   #", " ####", "     "}); // ɢ
        putMc('\u029C', new String[]{"     ", "     ", "#   #", "#   #", "#####", "#   #", "#   #", "     "}); // ʜ
        putMc('\u026A', new String[]{"   ", "   ", "###", " # ", " # ", " # ", "###", "   "}); // ɪ
        putMc('\u1D0A', new String[]{"     ", "     ", "  ###", "   # ", "   # ", "#  # ", " ##  ", "     "}); // ᴊ
        putMc('\u1D0B', new String[]{"     ", "     ", "#   #", "#  # ", "###  ", "#  # ", "#   #", "     "}); // ᴋ
        putMc('\u029F', new String[]{"     ", "     ", "#    ", "#    ", "#    ", "#    ", "#####", "     "}); // ʟ
        putMc('\u1D0D', new String[]{"     ", "     ", "#   #", "## ##", "# # #", "#   #", "#   #", "     "}); // ᴍ
        putMc('\u0274', new String[]{"     ", "     ", "#   #", "##  #", "# # #", "#  ##", "#   #", "     "}); // ɴ
        putMc('\u1D0F', new String[]{"     ", "     ", " ### ", "#   #", "#   #", "#   #", " ### ", "     "}); // ᴏ
        putMc('\u1D18', new String[]{"     ", "     ", "#### ", "#   #", "#### ", "#    ", "#    ", "     "}); // ᴘ
        putMc('\u01EB', new String[]{"     ", "     ", " ### ", "#   #", "#   #", "#  # ", " ## #", "     "}); // ǫ
        putMc('\uA7AF', new String[]{"     ", "     ", " ### ", "#   #", "#   #", "#  # ", " ## #", "     "}); // ꞯ
        putMc('\u0280', new String[]{"     ", "     ", "#### ", "#   #", "#### ", "#  # ", "#   #", "     "}); // ʀ
        putMc('\uA731', new String[]{"     ", "     ", " ####", "#    ", " ### ", "    #", "#### ", "     "}); // ꜱ
        putMc('\u1D1B', new String[]{"     ", "     ", "#####", "  #  ", "  #  ", "  #  ", "  #  ", "     "}); // ᴛ
        putMc('\u1D1C', new String[]{"     ", "     ", "#   #", "#   #", "#   #", "#   #", " ### ", "     "}); // ᴜ
        putMc('\u1D20', new String[]{"     ", "     ", "#   #", "#   #", "#   #", " # # ", "  #  ", "     "}); // ᴠ
        putMc('\u1D21', new String[]{"     ", "     ", "#   #", "#   #", "# # #", "## ##", "#   #", "     "}); // ᴡ
        putMc('\u028F', new String[]{"     ", "     ", "#   #", " # # ", "  #  ", "  #  ", "  #  ", "     "}); // ʏ
        putMc('\u1D22', new String[]{"     ", "     ", "#####", "   # ", "  #  ", " #   ", "#####", "     "}); // ᴢ
    }

    private static void putMc(char c, String[] rows) {
        MC_ASCII.put((int) c, rows);
    }

    private static final Map<Integer, UnifontGlyph> UNIFONT = new HashMap<>();
    private static boolean unifontLoaded = false;

    private static final Map<String, BufferedImage> EMOJI_CACHE = new ConcurrentHashMap<>();
    private static final BufferedImage MISSING_EMOJI = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);

    private MinecraftTagRenderer() {
    }

    private static synchronized void ensureUnifontLoaded() {
        if (unifontLoaded) return;
        unifontLoaded = true;
        loadUnifontHex("/fonts/unifont.hex.gz");
        loadUnifontHex("/fonts/unifont_upper.hex.gz");
    }

    private static void loadUnifontHex(String resourcePath) {
        try (InputStream raw = MinecraftTagRenderer.class.getResourceAsStream(resourcePath)) {
            if (raw == null) return;
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(new GZIPInputStream(raw), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    int colon = line.indexOf(':');
                    if (colon <= 0) continue;
                    int cp = Integer.parseInt(line.substring(0, colon), 16);
                    String hex = line.substring(colon + 1).trim();
                    if (hex.length() == 32 || hex.length() == 64) {
                        UNIFONT.put(cp, parseUnifontGlyph(hex));
                    }
                }
            }
        } catch (Exception ex) {
            ex.printStackTrace();
        }
    }

    private static UnifontGlyph parseUnifontGlyph(String hex) {
        boolean wide = hex.length() == 64;
        int rawWidth = wide ? 16 : 8;
        int[] rows = new int[16];
        int minX = rawWidth;
        int maxX = -1;

        for (int y = 0; y < 16; y++) {
            int rowBits = wide
                    ? Integer.parseInt(hex.substring(y * 4, y * 4 + 4), 16)
                    : Integer.parseInt(hex.substring(y * 2, y * 2 + 2), 16);
            rows[y] = rowBits;
            if (rowBits != 0) {
                for (int x = 0; x < rawWidth; x++) {
                    if (((rowBits >> (rawWidth - 1 - x)) & 1) != 0) {
                        if (x < minX) minX = x;
                        if (x > maxX) maxX = x;
                    }
                }
            }
        }
        if (maxX < minX) {
            minX = 0;
            maxX = 3;
        }
        return new UnifontGlyph(rows, rawWidth, minX, maxX);
    }

    public static boolean containsMinecraftFormatting(String text) {
        if (text == null || text.trim().isEmpty()) return false;
        if (HEX_CODE_PATTERN.matcher(text).find()) return true;

        int bareHexCount = 0;
        Matcher bareMatcher = BARE_HEX_PATTERN.matcher(text);
        while (bareMatcher.find()) {
            bareHexCount++;
            if (bareHexCount >= 2) return true;
        }

        int legacyCount = 0;
        Matcher legacyMatcher = LEGACY_CODE_PATTERN.matcher(text);
        while (legacyMatcher.find()) {
            legacyCount++;
            if (legacyCount >= 2 || (legacyCount >= 1 && bareHexCount >= 1)) return true;
        }
        return false;
    }

    public static List<String> extractTagBlocks(String message) {
        List<String> blocks = new ArrayList<>();
        if (message == null) return blocks;

        String[] lines = message.replace("\r\n", "\n").replace("\r", "\n").split("\n");
        StringBuilder current = new StringBuilder();

        for (String rawLine : lines) {
            String trimmed = rawLine.trim();
            if (trimmed.startsWith("```") || trimmed.equals("`")) {
                continue;
            }
            if (trimmed.startsWith("`") && trimmed.endsWith("`") && trimmed.length() > 2) {
                trimmed = trimmed.substring(1, trimmed.length() - 1).trim();
            }

            if (trimmed.isEmpty()) {
                if (current.length() > 0) {
                    blocks.add(current.toString());
                    current.setLength(0);
                }
                continue;
            }

            if (containsMinecraftFormatting(trimmed)) {
                if (current.length() > 0 && !Character.isWhitespace(current.charAt(current.length() - 1))) {
                    current.append(' ');
                }
                current.append(trimmed);
            } else {
                if (current.length() > 0) {
                    blocks.add(current.toString());
                    current.setLength(0);
                }
            }
        }
        if (current.length() > 0) {
            blocks.add(current.toString());
        }
        return blocks;
    }

    public static byte[] renderTagPreview(String rawTag, String playerName) throws Exception {
        ensureUnifontLoaded();
        if (playerName == null || playerName.trim().isEmpty()) {
            playerName = "Player";
        }
        String cleanName = playerName.trim();
        if (cleanName.length() > 20) {
            cleanName = cleanName.substring(0, 20);
        }

        List<StyledToken> tagTokens = tokenize(rawTag);
        String chatLine = "&f" + cleanName + " " + rawTag;
        List<StyledToken> chatTokens = tokenize(chatLine);

        // Minecraft pixel unit scale:
        // Big preview: 1 MC pixel = 4px (32px tall glyphs)
        // Chat preview: 1 MC pixel = 3px (24px tall glyphs — matches Minecraft GUI Scale 3)
        int bigUnit = 4;
        int chatUnit = 3;

        int bigWidth = measureTokens(tagTokens, bigUnit);
        int chatWidth = measureTokens(chatTokens, chatUnit);

        int padX = 24;
        int padY = 18;
        int gap = 16;

        int contentW = Math.max(bigWidth, chatWidth);
        int imgW = Math.max(460, Math.min(1500, contentW + padX * 2 + 24));

        int bigBarH = 14 * bigUnit;   // 56px
        int chatBarH = 13 * chatUnit; // 39px
        int imgH = padY * 2 + bigBarH + gap + chatBarH;

        BufferedImage image = new BufferedImage(imgW, imgH, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = image.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);

        // Authentic Minecraft in-game translucent chat backdrop (medium-dark stone/sky gray so dark tags match in-game brightness!)
        g.setColor(new Color(0x52555B));
        g.fillRect(0, 0, imgW, imgH);

        // Subtle Minecraft chat box background (55% black over the backdrop, matching vanilla Minecraft chat opacity)
        int barX = padX - 10;
        int barW = imgW - barX * 2;

        // Top bar: Big Tag Preview
        int y1 = padY;
        g.setColor(new Color(0, 0, 0, 145));
        g.fillRect(barX, y1, barW, bigBarH);
        drawTokens(g, tagTokens, padX, y1 + 3 * bigUnit, bigUnit);

        // Bottom bar: In-Game Minecraft Chat Preview
        int y2 = y1 + bigBarH + gap;
        g.setColor(new Color(0, 0, 0, 145));
        g.fillRect(barX, y2, barW, chatBarH);
        drawTokens(g, chatTokens, padX, y2 + 2 * chatUnit + (chatUnit / 2), chatUnit);

        g.dispose();

        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        ImageIO.write(image, "png", baos);
        return baos.toByteArray();
    }

    private static int measureTokens(List<StyledToken> tokens, int unit) {
        int x = 0;
        for (StyledToken token : tokens) {
            if (token.emojiCode != null) {
                x += 9 * unit;
                continue;
            }
            String[] mc = MC_ASCII.get(token.codePoint);
            if (mc != null) {
                int w = mc[0].length();
                x += (w + 1 + (token.bold ? 1 : 0)) * unit;
                continue;
            }
            UnifontGlyph ug = UNIFONT.get(token.codePoint);
            if (ug != null) {
                // Unifont is 16px tall vs Minecraft's 8px tall, so 1 Unifont px = 0.5 MC px
                int glyphMcPx = Math.max(2, (ug.maxX - ug.minX + 2) / 2);
                int boldPx = token.bold ? Math.max(1, (int) Math.ceil(unit / 2.0)) : 0;
                x += (glyphMcPx + 1) * unit + boldPx;
                continue;
            }
            x += 5 * unit;
        }
        return x;
    }

    private static void drawTokens(Graphics2D g, List<StyledToken> tokens, int startX, int topY, int unit) {
        int x = startX;

        for (StyledToken token : tokens) {
            Color fg = token.color;
            Color shadow = new Color(
                    (fg.getRed() & 0xFC) >> 2,
                    (fg.getGreen() & 0xFC) >> 2,
                    (fg.getBlue() & 0xFC) >> 2
            );

            if (token.emojiCode != null) {
                BufferedImage emojiImg = fetchTwemoji(token.emojiCode);
                if (emojiImg != null && emojiImg != MISSING_EMOJI) {
                    int size = 8 * unit;
                    g.drawImage(emojiImg, x, topY, size, size, null);
                    x += 9 * unit;
                    continue;
                }
            }

            int advance;
            String[] mc = MC_ASCII.get(token.codePoint);
            if (mc != null) {
                drawMcGlyph(g, mc, x + unit, topY + unit, unit, shadow, token.bold, token.italic);
                drawMcGlyph(g, mc, x, topY, unit, fg, token.bold, token.italic);
                advance = (mc[0].length() + 1 + (token.bold ? 1 : 0)) * unit;
            } else {
                UnifontGlyph ug = UNIFONT.get(token.codePoint);
                if (ug != null) {
                    drawUnifontGlyph(g, ug, x + unit, topY + unit, unit, shadow, token.bold, token.italic);
                    drawUnifontGlyph(g, ug, x, topY, unit, fg, token.bold, token.italic);
                    int glyphMcPx = Math.max(2, (ug.maxX - ug.minX + 2) / 2);
                    int boldPx = token.bold ? Math.max(1, (int) Math.ceil(unit / 2.0)) : 0;
                    advance = (glyphMcPx + 1) * unit + boldPx;
                } else {
                    advance = 5 * unit;
                }
            }

            if (token.underline) {
                int uy = topY + 8 * unit;
                g.setColor(shadow);
                g.fillRect(x + unit, uy + unit, advance, unit);
                g.setColor(fg);
                g.fillRect(x, uy, advance, unit);
            }
            if (token.strikethrough) {
                int sy = topY + 3 * unit;
                g.setColor(shadow);
                g.fillRect(x + unit, sy + unit, advance, unit);
                g.setColor(fg);
                g.fillRect(x, sy, advance, unit);
            }

            x += advance;
        }
    }

    private static void drawMcGlyph(Graphics2D g, String[] rows, int x, int y, int unit, Color color, boolean bold, boolean italic) {
        g.setColor(color);
        for (int row = 0; row < rows.length; row++) {
            String line = rows[row];
            int italicShift = italic ? ((7 - row) / 3) * (unit / 2) : 0;
            for (int col = 0; col < line.length(); col++) {
                if (line.charAt(col) == '#') {
                    int px = x + col * unit + italicShift;
                    int py = y + row * unit;
                    g.fillRect(px, py, unit, unit);
                    if (bold) {
                        g.fillRect(px + unit, py, unit, unit);
                    }
                }
            }
        }
    }

    private static void drawUnifontGlyph(Graphics2D g, UnifontGlyph ug, int x, int y, int unit, Color color, boolean bold, boolean italic) {
        g.setColor(color);
        // Unifont is 16px tall; render into Minecraft's 8*unit height -> each unifont px = unit/2.0
        double sub = unit / 2.0;
        int cellW = Math.max(1, (int) Math.ceil(sub));
        int cellH = Math.max(1, (int) Math.ceil(sub));

        for (int row = 0; row < 16; row++) {
            int bits = ug.rows[row];
            if (bits == 0) continue;
            int italicShift = italic ? (int) Math.round(((15 - row) / 6.0) * sub) : 0;
            for (int col = ug.minX; col <= ug.maxX; col++) {
                if (((bits >> (ug.rawWidth - 1 - col)) & 1) != 0) {
                    int px = x + (int) Math.round((col - ug.minX) * sub) + italicShift;
                    int py = y + (int) Math.round(row * sub);
                    g.fillRect(px, py, cellW, cellH);
                    if (bold) {
                        g.fillRect(px + cellW, py, cellW, cellH);
                    }
                }
            }
        }
    }

    private static List<StyledToken> tokenize(String input) {
        List<StyledToken> out = new ArrayList<>();
        if (input == null) return out;

        Color color = Color.WHITE;
        boolean bold = false;
        boolean italic = false;
        boolean underline = false;
        boolean strikethrough = false;

        int i = 0;
        int len = input.length();
        while (i < len) {
            char c = input.charAt(i);

            // &#RRGGBB or §#RRGGBB
            if ((c == '&' || c == '\u00A7') && i + 7 < len && input.charAt(i + 1) == '#') {
                String hex = input.substring(i + 2, i + 8);
                if (isHex(hex)) {
                    color = new Color(Integer.parseInt(hex, 16));
                    bold = italic = underline = strikethrough = false;
                    i += 8;
                    continue;
                }
            }

            // &x&R&R&G&G&B&B (Bukkit hex format)
            if ((c == '&' || c == '\u00A7') && i + 13 < len
                    && (input.charAt(i + 1) == 'x' || input.charAt(i + 1) == 'X')) {
                StringBuilder hex = new StringBuilder(6);
                boolean ok = true;
                for (int k = 0; k < 6; k++) {
                    char sep = input.charAt(i + 2 + k * 2);
                    char h = input.charAt(i + 3 + k * 2);
                    if ((sep != '&' && sep != '\u00A7') || !isHexChar(h)) {
                        ok = false;
                        break;
                    }
                    hex.append(h);
                }
                if (ok) {
                    color = new Color(Integer.parseInt(hex.toString(), 16));
                    bold = italic = underline = strikethrough = false;
                    i += 14;
                    continue;
                }
            }

            // Bare #RRGGBB
            if (c == '#' && i + 6 < len) {
                String hex = input.substring(i + 1, i + 7);
                if (isHex(hex)) {
                    color = new Color(Integer.parseInt(hex, 16));
                    bold = italic = underline = strikethrough = false;
                    i += 7;
                    continue;
                }
            }

            // Legacy &a / §l etc.
            if ((c == '&' || c == '\u00A7') && i + 1 < len) {
                char code = Character.toLowerCase(input.charAt(i + 1));
                if (LEGACY_COLORS.containsKey(code)) {
                    color = LEGACY_COLORS.get(code);
                    bold = italic = underline = strikethrough = false;
                    i += 2;
                    continue;
                } else if (code == 'l') {
                    bold = true;
                    i += 2;
                    continue;
                } else if (code == 'o') {
                    italic = true;
                    i += 2;
                    continue;
                } else if (code == 'n') {
                    underline = true;
                    i += 2;
                    continue;
                } else if (code == 'm') {
                    strikethrough = true;
                    i += 2;
                    continue;
                } else if (code == 'k') {
                    i += 2;
                    continue;
                } else if (code == 'r') {
                    color = Color.WHITE;
                    bold = italic = underline = strikethrough = false;
                    i += 2;
                    continue;
                }
            }

            int cp = input.codePointAt(i);
            int charCount = Character.charCount(cp);

            if (isColorEmojiStart(cp)) {
                List<Integer> seq = new ArrayList<>();
                seq.add(cp);
                int nextIdx = i + charCount;

                while (nextIdx < len) {
                    int ncp = input.codePointAt(nextIdx);
                    int ncc = Character.charCount(ncp);
                    if (ncp == 0xFE0F) {
                        nextIdx += ncc;
                    } else if (ncp == 0x200D) {
                        seq.add(ncp);
                        nextIdx += ncc;
                        if (nextIdx < len) {
                            int after = input.codePointAt(nextIdx);
                            seq.add(after);
                            nextIdx += Character.charCount(after);
                        }
                    } else if (ncp >= 0x1F3FB && ncp <= 0x1F3FF) {
                        seq.add(ncp);
                        nextIdx += ncc;
                    } else {
                        break;
                    }
                }

                StringBuilder codeBuilder = new StringBuilder();
                for (int k = 0; k < seq.size(); k++) {
                    if (k > 0) codeBuilder.append('-');
                    codeBuilder.append(Integer.toHexString(seq.get(k)).toLowerCase(Locale.ROOT));
                }
                out.add(new StyledToken(cp, codeBuilder.toString(), color, bold, italic, underline, strikethrough));
                i = nextIdx;
                continue;
            }

            if (cp == 0xFE0F || cp == 0xFE0E) {
                i += charCount;
                continue;
            }

            out.add(new StyledToken(cp, null, color, bold, italic, underline, strikethrough));
            i += charCount;
        }
        return out;
    }

    private static boolean isColorEmojiStart(int cp) {
        return (cp >= 0x1F300 && cp <= 0x1FAFF)
                || (cp >= 0x2600 && cp <= 0x26FF && isCommonEmojiSymbol(cp))
                || (cp >= 0x2700 && cp <= 0x27BF && isCommonEmojiSymbol(cp));
    }

    private static boolean isCommonEmojiSymbol(int cp) {
        switch (cp) {
            case 0x2600: case 0x2601: case 0x2603: case 0x2604: case 0x2614: case 0x2615:
            case 0x2620: case 0x2622: case 0x2623: case 0x262E: case 0x262F: case 0x2638:
            case 0x263A: case 0x265F: case 0x2660: case 0x2663: case 0x2665: case 0x2666:
            case 0x2668: case 0x267B: case 0x2693: case 0x2694: case 0x2695: case 0x2696:
            case 0x2697: case 0x2699: case 0x269B: case 0x269C: case 0x26A0: case 0x26A1:
            case 0x26B0: case 0x26B1: case 0x26BD: case 0x26BE: case 0x26C4: case 0x26C5:
            case 0x26CF: case 0x26D1: case 0x26D3: case 0x26D4: case 0x26E9: case 0x26EA:
            case 0x26F0: case 0x26F1: case 0x26F2: case 0x26F3: case 0x26F4: case 0x26F5:
            case 0x26F7: case 0x26F8: case 0x26FA: case 0x26FD:
            case 0x2702: case 0x2705: case 0x2708: case 0x2709: case 0x270A: case 0x270B:
            case 0x270C: case 0x270D: case 0x270F: case 0x2712: case 0x2728: case 0x2733:
            case 0x2734: case 0x2744: case 0x2747: case 0x274C: case 0x274E: case 0x2753:
            case 0x2754: case 0x2755: case 0x2757: case 0x2763: case 0x2764:
                return true;
            default:
                return false;
        }
    }

    private static BufferedImage fetchTwemoji(String code) {
        BufferedImage cached = EMOJI_CACHE.get(code);
        if (cached != null) return cached;

        try {
            URL url = new URL("https://cdn.jsdelivr.net/gh/twitter/twemoji@14.0.2/assets/72x72/" + code + ".png");
            HttpURLConnection conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(3000);
            conn.setReadTimeout(3000);
            conn.setRequestProperty("User-Agent", "SpotBot-TagRenderer");
            if (conn.getResponseCode() == 200) {
                try (InputStream is = conn.getInputStream()) {
                    BufferedImage img = ImageIO.read(is);
                    if (img != null) {
                        EMOJI_CACHE.put(code, img);
                        return img;
                    }
                }
            }
        } catch (Exception ignored) {
        }
        EMOJI_CACHE.put(code, MISSING_EMOJI);
        return MISSING_EMOJI;
    }

    private static boolean isHex(String s) {
        if (s.length() != 6) return false;
        for (int i = 0; i < 6; i++) {
            if (!isHexChar(s.charAt(i))) return false;
        }
        return true;
    }

    private static boolean isHexChar(char c) {
        return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
    }

    private static final class UnifontGlyph {
        final int[] rows;
        final int rawWidth;
        final int minX;
        final int maxX;

        UnifontGlyph(int[] rows, int rawWidth, int minX, int maxX) {
            this.rows = rows;
            this.rawWidth = rawWidth;
            this.minX = minX;
            this.maxX = maxX;
        }
    }

    private static final class StyledToken {
        final int codePoint;
        final String emojiCode;
        final Color color;
        final boolean bold;
        final boolean italic;
        final boolean underline;
        final boolean strikethrough;

        StyledToken(int codePoint, String emojiCode, Color color, boolean bold, boolean italic, boolean underline, boolean strikethrough) {
            this.codePoint = codePoint;
            this.emojiCode = emojiCode;
            this.color = color;
            this.bold = bold;
            this.italic = italic;
            this.underline = underline;
            this.strikethrough = strikethrough;
        }
    }
}
