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
    private static final Pattern SINGLE_MC_CODE_PATTERN = Pattern.compile("(?i)(?:^|\\s)[&\u00A7][0-9a-fk-or](?=\\S)");
    private static final Pattern DISCORD_CUSTOM_EMOJI_PATTERN = Pattern.compile("<a?:([A-Za-z0-9_]{2,48}):\\d+>");

    /**
     * Maps Discord-converted Unicode emojis back to EvergreenChat's in-game :sprite: shortcodes.
     * Ordered longest-first so multi-codepoint ZWJ / FE0F sequences match before single codepoints.
     * Note: U+2764+FE0F (❤️ from Discord :heart:) maps to :heart:, while bare U+2764 (❤) is left
     * untouched so players pasting colored text hearts keep them as tintable Unicode.
     */
    private static final List<String[]> DISCORD_EMOJI_TO_MC_SPRITE;
    static {
        List<String[]> list = new ArrayList<>();
        // Multi-codepoint & FE0F-specific sequences first
        list.add(new String[]{"\uD83D\uDC3B\u200D\u2744\uFE0F", ":polar_bear:"}); // 🐻‍❄️
        list.add(new String[]{"\uD83D\uDC3B\u200D\u2744", ":polar_bear:"});       // 🐻‍❄
        list.add(new String[]{"\uD83D\uDC08\u200D\u2B1B", ":black_cat:"});        // 🐈‍⬛
        list.add(new String[]{"\u2764\uFE0F", ":heart:"});                         // ❤️ (only FE0F form)
        // Mob heads & shortcuts
        list.add(new String[]{"\uD83D\uDC1D", ":bee:"});           // 🐝
        list.add(new String[]{"\uD83D\uDC31", ":cat:"});           // 🐱
        list.add(new String[]{"\uD83D\uDC36", ":dog:"});           // 🐶
        list.add(new String[]{"\uD83D\uDC3A", ":wolf:"});          // 🐺
        list.add(new String[]{"\uD83E\uDD8A", ":fox:"});           // 🦊
        list.add(new String[]{"\uD83D\uDC38", ":frog:"});          // 🐸
        list.add(new String[]{"\uD83D\uDC3C", ":panda:"});         // 🐼
        list.add(new String[]{"\uD83D\uDC37", ":pig:"});           // 🐷
        list.add(new String[]{"\uD83D\uDC2E", ":cow:"});           // 🐮
        list.add(new String[]{"\uD83D\uDC11", ":sheep:"});         // 🐑
        list.add(new String[]{"\uD83D\uDC14", ":chicken:"});       // 🐔
        list.add(new String[]{"\uD83D\uDC30", ":rabbit:"});        // 🐰
        list.add(new String[]{"\uD83E\uDD9C", ":parrot:"});        // 🦜
        list.add(new String[]{"\uD83D\uDC22", ":turtle:"});        // 🐢
        list.add(new String[]{"\uD83D\uDC2C", ":dolphin:"});       // 🐬
        list.add(new String[]{"\uD83E\uDD91", ":squid:"});         // 🦑
        list.add(new String[]{"\uD83D\uDC2B", ":camel:"});         // 🐫 (Discord :camel:)
        list.add(new String[]{"\uD83D\uDC2A", ":camel:"});         // 🐪 (Discord :dromedary_camel:)
        list.add(new String[]{"\uD83D\uDC34", ":horse:"});         // 🐴
        list.add(new String[]{"\uD83E\uDECF", ":donkey:"});        // 🫏
        list.add(new String[]{"\uD83E\uDD99", ":llama:"});         // 🦙
        list.add(new String[]{"\uD83D\uDC10", ":goat:"});          // 🐐
        list.add(new String[]{"\uD83E\uDD87", ":bat:"});           // 🦇
        list.add(new String[]{"\uD83D\uDD77", ":spider:"});        // 🕷️
        list.add(new String[]{"\uD83E\uDDDF", ":zombie:"});        // 🧟
        list.add(new String[]{"\uD83D\uDC09", ":dragon:"});        // 🐉
        list.add(new String[]{"\u26C4", ":snowman:"});             // ⛄ (Discord :snowman:)
        list.add(new String[]{"\u2603", ":snowman:"});             // ☃️ (Discord :snowman2:)
        list.add(new String[]{"\uD83D\uDC1F", ":fish:"});          // 🐟
        list.add(new String[]{"\uD83D\uDC20", ":tropical_fish:"}); // 🐠
        list.add(new String[]{"\uD83D\uDC80", ":skull:"});         // 💀 (bare ☠ left untouched)
        // HUD / particle / painting / shortcut sprites
        list.add(new String[]{"\uD83D\uDD25", ":fire:"});          // 🔥
        list.add(new String[]{"\uD83D\uDD17", ":link:"});          // 🔗
        list.add(new String[]{"\u2747", ":sparkle:"});             // ❇️
        list.add(new String[]{"\uD83D\uDE20", ":angry:"});         // 😠
        list.add(new String[]{"\u26CF", ":pick:"});                // ⛏️
        list.add(new String[]{"\uD83D\uDC90", ":bouquet:"});       // 💐
        // Vanilla Minecraft items & blocks whose exact names are Discord shortcodes
        list.add(new String[]{"\uD83C\uDF4E", ":apple:"});         // 🍎
        list.add(new String[]{"\uD83C\uDF5E", ":bread:"});         // 🍞
        list.add(new String[]{"\uD83C\uDF82", ":cake:"});          // 🎂
        list.add(new String[]{"\uD83C\uDF6A", ":cookie:"});        // 🍪
        list.add(new String[]{"\uD83E\uDD5A", ":egg:"});           // 🥚
        list.add(new String[]{"\uD83E\uDD55", ":carrot:"});        // 🥕
        list.add(new String[]{"\uD83E\uDD54", ":potato:"});        // 🥔
        list.add(new String[]{"\uD83C\uDF48", ":melon:"});         // 🍈
        list.add(new String[]{"\uD83C\uDF83", ":pumpkin:"});       // 🎃
        list.add(new String[]{"\uD83C\uDF35", ":cactus:"});        // 🌵
        list.add(new String[]{"\uD83C\uDF8D", ":bamboo:"});        // 🎍
        list.add(new String[]{"\uD83C\uDF3B", ":sunflower:"});     // 🌻
        list.add(new String[]{"\uD83E\uDDB4", ":bone:"});          // 🦴
        list.add(new String[]{"\uD83E\uDEB6", ":feather:"});       // 🪶
        list.add(new String[]{"\uD83D\uDD14", ":bell:"});          // 🔔
        list.add(new String[]{"\uD83D\uDD6F", ":candle:"});        // 🕯️
        list.add(new String[]{"\uD83E\uDDED", ":compass:"});       // 🧭
        list.add(new String[]{"\uD83E\uDEA3", ":bucket:"});        // 🪣
        list.add(new String[]{"\uD83E\uDE9C", ":ladder:"});        // 🪜
        list.add(new String[]{"\u26D3", ":chain:"});               // ⛓️
        list.add(new String[]{"\uD83D\uDCD6", ":book:"});          // 📖
        list.add(new String[]{"\uD83D\uDDFA", ":map:"});           // 🗺️
        list.add(new String[]{"\uD83D\uDE47", ":bow:"});           // 🙇 (Discord :bow:)
        list.add(new String[]{"\uD83E\uDDF1", ":bricks:"});        // 🧱
        list.add(new String[]{"\uD83E\uDDFD", ":sponge:"});        // 🧽
        list.add(new String[]{"\uD83D\uDD31", ":trident:"});       // 🔱
        list.add(new String[]{"\uD83C\uDFEE", ":lantern:"});       // 🏮 (Discord :lantern:)
        list.add(new String[]{"\uD83E\uDDE9", ":jigsaw:"});        // 🧩 (Discord :jigsaw:)
        DISCORD_EMOJI_TO_MC_SPRITE = Collections.unmodifiableList(list);
    }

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
        if (SINGLE_MC_CODE_PATTERN.matcher(text).find()) return true;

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

    /**
     * Strips any outer Discord code wrappers (`...`, ``...``, ```...```, ```lang\n...\n```)
     * and collapses accidental newlines into a single clean Minecraft tag string.
     */
    public static String sanitizeTagString(String raw) {
        if (raw == null) return "";
        String s = raw.replace("\r\n", "\n").replace("\r", "\n").trim();

        // Repeatedly unwrap matching outer backtick fences/inline-code wrappers
        boolean changed = true;
        while (changed && s.length() >= 2) {
            changed = false;
            if (s.startsWith("```") && s.endsWith("```") && s.length() >= 6) {
                String inner = s.substring(3, s.length() - 3);
                // Strip optional language tag on first line (e.g. ```txt\n...)
                int nl = inner.indexOf('\n');
                if (nl >= 0) {
                    String first = inner.substring(0, nl).trim();
                    if (first.matches("[A-Za-z0-9_-]{1,16}") && !containsMinecraftFormatting(first)) {
                        inner = inner.substring(nl + 1);
                    }
                }
                s = inner.trim();
                changed = true;
            } else if (s.startsWith("`") && s.endsWith("`")) {
                int lead = 0;
                while (lead < s.length() && s.charAt(lead) == '`') lead++;
                int trail = 0;
                while (trail < s.length() && s.charAt(s.length() - 1 - trail) == '`') trail++;
                int strip = Math.min(lead, trail);
                if (strip > 0 && strip * 2 < s.length()) {
                    s = s.substring(strip, s.length() - strip).trim();
                    changed = true;
                }
            }
        }

        // Collapse newlines smartly: join directly if next line starts with a color/hex code, else single space
        if (s.indexOf('\n') >= 0) {
            String[] parts = s.split("\n");
            StringBuilder joined = new StringBuilder();
            for (String part : parts) {
                String t = part.trim();
                if (t.isEmpty()) continue;
                if (joined.length() > 0) {
                    char first = t.charAt(0);
                    boolean startsWithColor = (first == '&' || first == '\u00A7' || first == '#');
                    char prevLast = joined.charAt(joined.length() - 1);
                    if (!startsWithColor && !Character.isWhitespace(prevLast)) {
                        joined.append(' ');
                    }
                }
                joined.append(t);
            }
            s = joined.toString();
        }
        s = restoreDiscordEmojis(s);
        return s.trim();
    }

    /**
     * Restores Discord-converted custom emojis (<:name:id> / <a:name:id>) and standard Discord
     * Unicode emojis that collide with Evergreen's in-game :sprite: tokens (like 🐝 -> :bee:)
     * back to their :shortcode: form. Prefixing an emoji with a backslash (\🐝) keeps it literal.
     */
    public static String restoreDiscordEmojis(String text) {
        if (text == null || text.isEmpty()) return "";

        // 1. Convert custom Discord server emojis (<:bee:123456789> or <a:heart:123456789>) -> :name:
        String s = DISCORD_CUSTOM_EMOJI_PATTERN.matcher(text).replaceAll(":$1:");

        // 2. Convert Discord-mangled Unicode emojis that map to Evergreen in-game :sprite: tokens
        StringBuilder out = new StringBuilder(s.length());
        int i = 0;
        int len = s.length();
        while (i < len) {
            if (s.charAt(i) == '\\' && i + 1 < len) {
                String[] escaped = matchDiscordEmoji(s, i + 1);
                if (escaped != null) {
                    int end = i + 1 + escaped[0].length();
                    if (!escaped[0].endsWith("\uFE0F") && end < len && s.charAt(end) == '\uFE0F') {
                        end++;
                    }
                    out.append(s, i + 1, end);
                    i = end;
                    continue;
                }
            }
            String[] match = matchDiscordEmoji(s, i);
            if (match != null) {
                out.append(match[1]);
                i += match[0].length();
                if (!match[0].endsWith("\uFE0F") && i < len && s.charAt(i) == '\uFE0F') {
                    i++;
                }
                continue;
            }
            out.append(s.charAt(i));
            i++;
        }
        return out.toString();
    }

    private static String[] matchDiscordEmoji(String s, int offset) {
        for (String[] entry : DISCORD_EMOJI_TO_MC_SPRITE) {
            if (s.startsWith(entry[0], offset)) {
                return entry;
            }
        }
        return null;
    }

    /**
     * Wraps a tag string in Discord inline code so Discord won't convert :shortcodes: into emojis
     * or mangle underscores/asterisks into markdown italics/bold.
     */
    public static String formatForDiscordCode(String tag) {
        String clean = sanitizeTagString(tag);
        if (clean.isEmpty()) return "";
        if (!clean.contains("`")) {
            return "`" + clean + "`";
        }
        // If tag itself somehow contains a backtick, use double backticks with padding spaces
        return "`` " + clean.replace("``", "` `") + " ``";
    }

    public static List<String> extractTagBlocks(String message) {
        List<String> blocks = new ArrayList<>();
        if (message == null) return blocks;

        String normalized = message.replace("\r\n", "\n").replace("\r", "\n").trim();
        if (normalized.isEmpty()) return blocks;

        // If the entire message is wrapped in a single code fence or inline backticks, treat it as one tag block
        if ((normalized.startsWith("```") && normalized.endsWith("```") && normalized.indexOf("```", 3) == normalized.length() - 3)
                || (normalized.startsWith("`") && normalized.endsWith("`") && !normalized.contains("\n"))) {
            String unwrapped = sanitizeTagString(normalized);
            if (!unwrapped.isEmpty() && containsMinecraftFormatting(unwrapped)) {
                blocks.add(unwrapped);
                return blocks;
            }
        }

        String[] lines = normalized.split("\n");
        StringBuilder current = new StringBuilder();
        boolean insideFence = false;
        StringBuilder fenceBuf = new StringBuilder();

        for (String rawLine : lines) {
            String trimmed = rawLine.trim();

            // Handle fenced code blocks (``` ... ```)
            if (trimmed.startsWith("```")) {
                if (!insideFence && trimmed.endsWith("```") && trimmed.length() > 6) {
                    // Single-line fenced code block: ```tag here```
                    String single = sanitizeTagString(trimmed);
                    if (!single.isEmpty() && containsMinecraftFormatting(single)) {
                        if (current.length() > 0) {
                            blocks.add(sanitizeTagString(current.toString()));
                            current.setLength(0);
                        }
                        blocks.add(single);
                    }
                    continue;
                }
                if (!insideFence) {
                    if (current.length() > 0) {
                        blocks.add(sanitizeTagString(current.toString()));
                        current.setLength(0);
                    }
                    insideFence = true;
                    fenceBuf.setLength(0);
                    String afterOpen = trimmed.substring(3).trim();
                    if (!afterOpen.isEmpty() && (!afterOpen.matches("[A-Za-z0-9_-]{1,16}") || containsMinecraftFormatting(afterOpen))) {
                        fenceBuf.append(afterOpen);
                    }
                } else {
                    insideFence = false;
                    String content = sanitizeTagString(fenceBuf.toString());
                    if (!content.isEmpty() && containsMinecraftFormatting(content)) {
                        blocks.add(content);
                    }
                    fenceBuf.setLength(0);
                }
                continue;
            }

            if (insideFence) {
                if (fenceBuf.length() > 0) fenceBuf.append('\n');
                fenceBuf.append(trimmed);
                continue;
            }

            if (trimmed.equals("`")) {
                continue;
            }
            trimmed = sanitizeTagString(trimmed);

            if (trimmed.isEmpty()) {
                if (current.length() > 0) {
                    blocks.add(sanitizeTagString(current.toString()));
                    current.setLength(0);
                }
                continue;
            }

            if (containsMinecraftFormatting(trimmed)) {
                if (current.length() > 0) {
                    current.append('\n');
                }
                current.append(trimmed);
            } else {
                if (current.length() > 0) {
                    blocks.add(sanitizeTagString(current.toString()));
                    current.setLength(0);
                }
            }
        }
        if (insideFence && fenceBuf.length() > 0) {
            String content = sanitizeTagString(fenceBuf.toString());
            if (!content.isEmpty() && containsMinecraftFormatting(content)) {
                blocks.add(content);
            }
        }
        if (current.length() > 0) {
            blocks.add(sanitizeTagString(current.toString()));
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

        List<StyledToken> tagTokens = tokenize(MinecraftSpriteResolver.expandClassicEmojis(rawTag));
        String chatLine = "&f" + cleanName + " " + MinecraftSpriteResolver.expandClassicEmojis(rawTag);
        List<StyledToken> chatTokens = tokenize(chatLine);

        // Minecraft pixel unit scale (even integer units so Unifont's 0.5-MC-px grid aligns to exact pixels!):
        // Big preview: 1 MC pixel = 4px (32px tall glyphs, 2px Unifont pixels)
        // Chat preview: 1 MC pixel = 2px (16px tall glyphs, 1px Unifont pixels — exact Minecraft GUI Scale 2)
        int bigUnit = 4;
        int chatUnit = 2;

        int bigWidth = measureTokens(tagTokens, bigUnit);
        int chatWidth = measureTokens(chatTokens, chatUnit);

        int padX = 24;
        int padY = 18;
        int gap = 14;

        int contentW = Math.max(bigWidth, chatWidth);
        int imgW = Math.max(420, Math.min(1500, contentW + padX * 2 + 24));

        int bigBarH = 14 * bigUnit;   // 56px
        int chatBarH = 14 * chatUnit; // 28px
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
        drawTokens(g, chatTokens, padX, y2 + 3 * chatUnit, chatUnit);

        g.dispose();

        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        ImageIO.write(image, "png", baos);
        return baos.toByteArray();
    }

    private static int measureTokens(List<StyledToken> tokens, int unit) {
        int x = 0;
        for (StyledToken token : tokens) {
            if (token.spriteImage != null || token.emojiCode != null) {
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

            if (token.spriteImage != null) {
                int size = 8 * unit;
                g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
                g.drawImage(token.spriteImage, x, topY, size, size, null);
                g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
                x += 9 * unit;
                continue;
            }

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
        // Unifont is 16px tall; with even unit (4 or 2), sub is an exact integer (2px or 1px)!
        int sub = Math.max(1, unit / 2);

        for (int row = 0; row < 16; row++) {
            int bits = ug.rows[row];
            if (bits == 0) continue;
            int italicShift = italic ? ((15 - row) / 5) * sub : 0;
            for (int col = ug.minX; col <= ug.maxX; col++) {
                if (((bits >> (ug.rawWidth - 1 - col)) & 1) != 0) {
                    int px = x + (col - ug.minX) * sub + italicShift;
                    int py = y + row * sub;
                    g.fillRect(px, py, sub, sub);
                    if (bold) {
                        g.fillRect(px + sub, py, sub, sub);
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

            // EvergreenChat Minecraft :sprite:, :mob:, :item:, :block:, :head:<user>: tokens
            if (c == ':') {
                Matcher spriteMatcher = MinecraftSpriteResolver.TOKEN_PATTERN.matcher(input);
                spriteMatcher.region(i, len);
                if (spriteMatcher.lookingAt()) {
                    String spriteToken = spriteMatcher.group(1);
                    BufferedImage spriteImg = MinecraftSpriteResolver.resolveSprite(spriteToken);
                    if (spriteImg != null) {
                        out.add(new StyledToken(0, null, spriteImg, color, bold, italic, underline, strikethrough));
                        i = spriteMatcher.end();
                        continue;
                    }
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
                out.add(new StyledToken(cp, codeBuilder.toString(), null, color, bold, italic, underline, strikethrough));
                i = nextIdx;
                continue;
            }

            if (cp == 0xFE0F || cp == 0xFE0E) {
                i += charCount;
                continue;
            }

            out.add(new StyledToken(cp, null, null, color, bold, italic, underline, strikethrough));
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
        final BufferedImage spriteImage;
        final Color color;
        final boolean bold;
        final boolean italic;
        final boolean underline;
        final boolean strikethrough;

        StyledToken(int codePoint, String emojiCode, BufferedImage spriteImage, Color color, boolean bold, boolean italic, boolean underline, boolean strikethrough) {
            this.codePoint = codePoint;
            this.emojiCode = emojiCode;
            this.spriteImage = spriteImage;
            this.color = color;
            this.bold = bold;
            this.italic = italic;
            this.underline = underline;
            this.strikethrough = strikethrough;
        }
    }
}
