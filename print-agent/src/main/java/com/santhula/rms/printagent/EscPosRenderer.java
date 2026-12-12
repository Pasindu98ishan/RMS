package com.santhula.rms.printagent;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Turns the server's receipt document (contract ReceiptDocument) into ESC/POS bytes for an 80 mm printer in text mode
 * (English only, no images, ADR-003). Elements: TEXT, COLUMNS, RULE, FEED, CUT, DRAWER_KICK. Large text is double width
 * and height, so a line holds half as many characters.
 */
public final class EscPosRenderer {

    public static final byte[] INIT = {0x1B, 0x40};
    public static final byte[] CUT = {0x1D, 0x56, 0x42, 0x00};
    /** Pulse on pin 2: 25 x 2 ms on, 250 x 2 ms off. */
    public static final byte[] DRAWER_KICK = {0x1B, 0x70, 0x00, 0x19, (byte) 0xFA};
    private static final byte LF = 0x0A;

    public byte[] render(JsonNode document) {
        int width = document.path("width").asInt(48);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(INIT);
        for (JsonNode e : document.path("elements")) {
            switch (e.path("type").asText()) {
                case "TEXT" -> text(out, e, width);
                case "COLUMNS" -> columns(out, e, width);
                case "RULE" -> line(out, repeat(e.path("char").asText("-").isEmpty() ? "-" : e.path("char").asText("-").substring(0, 1), width));
                case "FEED" -> out.writeBytes(new byte[] {0x1B, 0x64, (byte) Math.max(1, Math.min(10, e.path("lines").asInt(1)))});
                case "CUT" -> out.writeBytes(CUT);
                case "DRAWER_KICK" -> out.writeBytes(DRAWER_KICK);
                default -> { }   // an element this agent does not know is skipped, not fatal
            }
        }
        return out.toByteArray();
    }

    private void text(ByteArrayOutputStream out, JsonNode e, int width) {
        boolean large = e.path("large").asBoolean(false);
        boolean bold = e.path("bold").asBoolean(false);
        out.writeBytes(new byte[] {0x1B, 0x61, align(e.path("align").asText("LEFT"))});
        if (bold) {
            out.writeBytes(new byte[] {0x1B, 0x45, 0x01});
        }
        if (large) {
            out.writeBytes(new byte[] {0x1D, 0x21, 0x11});
        }
        for (String part : wrap(e.path("text").asText(""), large ? width / 2 : width)) {
            line(out, part);
        }
        if (large) {
            out.writeBytes(new byte[] {0x1D, 0x21, 0x00});
        }
        if (bold) {
            out.writeBytes(new byte[] {0x1B, 0x45, 0x00});
        }
        out.writeBytes(new byte[] {0x1B, 0x61, 0x00});
    }

    private void columns(ByteArrayOutputStream out, JsonNode e, int width) {
        boolean bold = e.path("bold").asBoolean(false);
        if (bold) {
            out.writeBytes(new byte[] {0x1B, 0x45, 0x01});
        }
        line(out, columns(e.path("left").asText(""), e.path("right").asText(""), width));
        if (bold) {
            out.writeBytes(new byte[] {0x1B, 0x45, 0x00});
        }
    }

    /** Left text, spaces, right text, exactly {@code width} characters; the left part is cut when both do not fit. */
    static String columns(String left, String right, int width) {
        String r = right.length() > width ? right.substring(0, width) : right;
        int room = Math.max(0, width - r.length() - 1);
        String l = left.length() > room ? left.substring(0, room) : left;
        return l + " ".repeat(Math.max(1, width - l.length() - r.length())) + r;
    }

    /** Word wrap to {@code width}; a word longer than a line is split. */
    static List<String> wrap(String text, int width) {
        List<String> lines = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        for (String word : text.split(" ")) {
            while (word.length() > width) {
                if (!current.isEmpty()) {
                    lines.add(current.toString());
                    current.setLength(0);
                }
                lines.add(word.substring(0, width));
                word = word.substring(width);
            }
            if (current.isEmpty()) {
                current.append(word);
            } else if (current.length() + 1 + word.length() <= width) {
                current.append(' ').append(word);
            } else {
                lines.add(current.toString());
                current.setLength(0);
                current.append(word);
            }
        }
        if (!current.isEmpty() || lines.isEmpty()) {
            lines.add(current.toString());
        }
        return lines;
    }

    private static void line(ByteArrayOutputStream out, String text) {
        out.writeBytes(ascii(text));
        out.write(LF);
    }

    /** Printer text mode is ASCII here (English only); anything else becomes '?'. */
    static byte[] ascii(String text) {
        StringBuilder sb = new StringBuilder(text.length());
        for (char c : text.toCharArray()) {
            sb.append(c >= 0x20 && c < 0x7F ? c : '?');
        }
        return sb.toString().getBytes(StandardCharsets.US_ASCII);
    }

    private static byte align(String a) {
        return switch (a) {
            case "CENTER" -> 1;
            case "RIGHT" -> 2;
            default -> 0;
        };
    }

    private static String repeat(String ch, int width) {
        return ch.repeat(width);
    }
}
