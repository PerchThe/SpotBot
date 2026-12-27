package com.olziedev.spotbot.utils;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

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

    private static final Map<String, BufferedImage> EMOJI_CACHE = new ConcurrentHashMap<>();
    private static final BufferedImage MISSING_EMOJI = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);

    private static Font baseMonocraft;
    private static Font baseUnifont;
    private static Font baseUnifontUpper;
    private static Font baseFallback;
    private static boolean fontsLoaded = false;

    private MinecraftTagRenderer() {
    }

    private static synchronized void ensureFontsLoaded() {
        if (fontsLoaded) return;
        fontsLoaded = true;
        baseMonocraft = loadFont("/fonts/Monocraft.ttf");
        baseUnifont = loadFont("/fonts/unifont.otf");
        baseUnifontUpper = loadFont("/fonts/unifont_upper.otf");
        baseFallback = new Font(Font.SANS_SERIF, Font.PLAIN, 24);
    }

    private static Font loadFont(String resourcePath) {
        try (InputStream is = MinecraftTagRenderer.class.getResourceAsStream(resourcePath)) {
            if (is != null) {
                return Font.createFont(Font.TRUETYPE_FONT, is);
            }
        } catch (Exception ex) {
            ex.printStackTrace();
        }
        return null;
    }

    /**
     * Returns true if the message contains Minecraft hex codes (&#rrggbb, &x&r&r&g&g&b&b),
     * multiple #rrggbb hex codes, or at least two legacy &/§ formatting codes.
     */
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

    /**
     * Extracts formatted tag strings from a multi-line message, ignoring plain prose lines.
     * Consecutive formatted lines without blank lines in between are joined so wrapped Birdflop tags render as one tag.
     */
    public static List<String> extractTagBlocks(String message) {
        List<String> blocks = new ArrayList<>();
        if (message == null) return blocks;

        String[] lines = message.replace("\r\n", "\n").replace("\r", "\n").split("\n");
        StringBuilder current = new StringBuilder();

        for (String rawLine : lines) {
            String trimmed = rawLine.trim();
            // Strip surrounding backticks if player wrapped the tag in Discord code formatting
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
                if (current.length() > 0) {
                    // Add a space between wrapped lines unless previous line already ends with whitespace
                    if (!Character.isWhitespace(current.charAt(current.length() - 1))) {
                        current.append(' ');
                    }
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
        ensureFontsLoaded();
        if (playerName == null || playerName.trim().isEmpty()) {
            playerName = "Player";
        }
        String cleanName = playerName.trim();
        if (cleanName.length() > 20) {
            cleanName = cleanName.substring(0, 20);
        }

        List<StyledToken> tagTokens = tokenize(rawTag);
        String chatLine = rawTag + "&r &f" + cleanName + "&7: &fHey! How does my tag look?";
        List<StyledToken> chatTokens = tokenize(chatLine);

        float bigSize = 36f;
        float chatSize = 22f;
        int paddingX = 28;
        int paddingY = 22;
        int gapBetweenRows = 22;

        // Measure pass
        BufferedImage tmp = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);
        Graphics2D mg = tmp.createGraphics();
        int bigWidth = measureTokens(mg, tagTokens, bigSize);
        int chatWidth = measureTokens(mg, chatTokens, chatSize);
        mg.dispose();

        int contentWidth = Math.max(bigWidth, chatWidth);
        int imgWidth = Math.max(460, Math.min(1400, contentWidth + paddingX * 2 + 28));
        int bigBoxH = 64;
        int chatBoxH = 44;
        int labelH = 18;
        int imgHeight = paddingY * 2 + labelH + bigBoxH + gapBetweenRows + labelH + chatBoxH;

        BufferedImage image = new BufferedImage(imgWidth, imgHeight, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = image.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);

        // Background (dark Discord/Minecraft slate)
        g.setColor(new Color(0x1E1F22));
        g.fillRoundRect(0, 0, imgWidth, imgHeight, 16, 16);

        // Subtle outer border
        g.setColor(new Color(0x313338));
        g.drawRoundRect(0, 0, imgWidth - 1, imgHeight - 1, 16, 16);

        Font labelFont = (baseMonocraft != null ? baseMonocraft : baseFallback).deriveFont(Font.PLAIN, 12f);

        // Section 1: Tag Preview
        int y = paddingY;
        g.setFont(labelFont);
        g.setColor(new Color(0x949BA4));
        g.drawString("TAG PREVIEW", paddingX, y + 12);
        y += labelH;

        // Minecraft chat box for big tag
        g.setColor(new Color(0x0F1012));
        g.fillRoundRect(paddingX - 10, y, imgWidth - (paddingX - 10) * 2, bigBoxH, 10, 10);
        g.setColor(new Color(0x2B2D31));
        g.drawRoundRect(paddingX - 10, y, imgWidth - (paddingX - 10) * 2 - 1, bigBoxH - 1, 10, 10);

        drawTokens(g, tagTokens, paddingX + 4, y + 44, bigSize);
        y += bigBoxH + gapBetweenRows;

        // Section 2: In-Game Chat Preview
        g.setFont(labelFont);
        g.setColor(new Color(0x949BA4));
        g.drawString("IN-GAME CHAT PREVIEW", paddingX, y + 12);
        y += labelH;

        // Translucent-look dark Minecraft chat bar
        g.setColor(new Color(0x0B0C0E));
        g.fillRoundRect(paddingX - 10, y, imgWidth - (paddingX - 10) * 2, chatBoxH, 8, 8);
        g.setColor(new Color(0x232529));
        g.drawRoundRect(paddingX - 10, y, imgWidth - (paddingX - 10) * 2 - 1, chatBoxH - 1, 8, 8);

        drawTokens(g, chatTokens, paddingX + 4, y + 30, chatSize);

        g.dispose();

        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        ImageIO.write(image, "png", baos);
        return baos.toByteArray();
    }

    private static int measureTokens(Graphics2D g, List<StyledToken> tokens, float fontSize) {
        int x = 0;
        int emojiSize = Math.round(fontSize * 0.95f);
        int boldOffset = Math.max(1, Math.round(fontSize / 16f));

        for (StyledToken token : tokens) {
            if (token.emojiCode != null) {
                x += emojiSize + 2;
                continue;
            }
            Font font = pickFont(token.codePoint, fontSize);
            FontMetrics fm = g.getFontMetrics(font);
            String s = new String(Character.toChars(token.codePoint));
            int adv = fm.stringWidth(s);
            if (adv <= 0) adv = Math.round(fontSize * 0.5f);
            x += adv + (token.bold ? boldOffset : 0);
        }
        return x;
    }

    private static void drawTokens(Graphics2D g, List<StyledToken> tokens, int startX, int baselineY, float fontSize) {
        int x = startX;
        int shadowOffset = Math.max(1, Math.round(fontSize / 14f));
        int boldOffset = Math.max(1, Math.round(fontSize / 16f));
        int emojiSize = Math.round(fontSize * 0.95f);

        for (StyledToken token : tokens) {
            if (token.emojiCode != null) {
                BufferedImage emojiImg = fetchTwemoji(token.emojiCode);
                if (emojiImg != null && emojiImg != MISSING_EMOJI) {
                    int drawY = baselineY - Math.round(emojiSize * 0.82f);
                    g.drawImage(emojiImg, x, drawY, emojiSize, emojiSize, null);
                    x += emojiSize + 2;
                    continue;
                }
                // Fall back to glyph rendering if Twemoji fetch fails
            }

            Font font = pickFont(token.codePoint, fontSize);
            if (token.italic) {
                font = font.deriveFont(AffineTransform.getShearInstance(-0.22, 0));
            }
            g.setFont(font);
            FontMetrics fm = g.getFontMetrics(font);
            String ch = new String(Character.toChars(token.codePoint));
            int adv = fm.stringWidth(ch);
            if (adv <= 0) adv = Math.round(fontSize * 0.5f);

            Color fg = token.color;
            Color shadow = new Color(
                    (fg.getRed() & 0xFC) >> 2,
                    (fg.getGreen() & 0xFC) >> 2,
                    (fg.getBlue() & 0xFC) >> 2
            );

            // Drop shadow
            g.setColor(shadow);
            g.drawString(ch, x + shadowOffset, baselineY + shadowOffset);
            if (token.bold) {
                g.drawString(ch, x + boldOffset + shadowOffset, baselineY + shadowOffset);
            }

            // Foreground
            g.setColor(fg);
            g.drawString(ch, x, baselineY);
            if (token.bold) {
                g.drawString(ch, x + boldOffset, baselineY);
            }

            int totalAdv = adv + (token.bold ? boldOffset : 0);
            int lineThick = Math.max(2, Math.round(fontSize / 14f));

            if (token.underline) {
                int uy = baselineY + Math.max(3, Math.round(fontSize * 0.12f));
                g.setColor(shadow);
                g.fillRect(x + shadowOffset, uy + shadowOffset, totalAdv, lineThick);
                g.setColor(fg);
                g.fillRect(x, uy, totalAdv, lineThick);
            }
            if (token.strikethrough) {
                int sy = baselineY - Math.round(fontSize * 0.30f);
                g.setColor(shadow);
                g.fillRect(x + shadowOffset, sy + shadowOffset, totalAdv, lineThick);
                g.setColor(fg);
                g.fillRect(x, sy, totalAdv, lineThick);
            }

            x += totalAdv;
        }
    }

    private static Font pickFont(int codePoint, float size) {
        if (codePoint < 128 && baseMonocraft != null && baseMonocraft.canDisplay(codePoint)) {
            return baseMonocraft.deriveFont(Font.PLAIN, size);
        }
        if (baseMonocraft != null && baseMonocraft.canDisplay(codePoint)) {
            return baseMonocraft.deriveFont(Font.PLAIN, size);
        }
        if (codePoint <= 0xFFFF && baseUnifont != null && baseUnifont.canDisplay(codePoint)) {
            return baseUnifont.deriveFont(Font.PLAIN, size * 1.08f);
        }
        if (codePoint > 0xFFFF && baseUnifontUpper != null && baseUnifontUpper.canDisplay(codePoint)) {
            return baseUnifontUpper.deriveFont(Font.PLAIN, size * 1.08f);
        }
        if (baseUnifont != null && baseUnifont.canDisplay(codePoint)) {
            return baseUnifont.deriveFont(Font.PLAIN, size * 1.08f);
        }
        return baseFallback.deriveFont(Font.PLAIN, size);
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

            // Check if this starts a color emoji sequence (Twemoji)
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

            // Skip lone variation selectors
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
        // Supplemental pictographs, emoticons, transport, flags, dingbats/misc emoji
        return (cp >= 0x1F300 && cp <= 0x1FAFF)
                || (cp >= 0x2600 && cp <= 0x26FF && isCommonEmojiSymbol(cp))
                || (cp >= 0x2700 && cp <= 0x27BF && isCommonEmojiSymbol(cp));
    }

    private static boolean isCommonEmojiSymbol(int cp) {
        // Keep geometric/text symbols like ✦ ❆ ⟡ ⊕ rendered in tinted Unifont,
        // and send pictorial emojis like ⚔ ❤ ✨ ⭐ ⚡ ☀ ☁ ❄ ☠ ⚜ to Twemoji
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
