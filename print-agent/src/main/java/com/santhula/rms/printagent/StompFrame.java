package com.santhula.rms.printagent;

import java.util.LinkedHashMap;
import java.util.Map;

/** A STOMP 1.2 frame: command, headers, body; frames end with a NUL character. Only what the agent needs. */
public record StompFrame(String command, Map<String, String> headers, String body) {

    public static final char NUL = '\0';

    public String serialize() {
        StringBuilder sb = new StringBuilder(command).append('\n');
        headers.forEach((k, v) -> sb.append(k).append(':').append(v).append('\n'));
        return sb.append('\n').append(body == null ? "" : body).append(NUL).toString();
    }

    /** Parses one frame (without or with its trailing NUL). Heart-beat newlines alone give null. */
    public static StompFrame parse(String raw) {
        String text = raw.endsWith(String.valueOf(NUL)) ? raw.substring(0, raw.length() - 1) : raw;
        text = text.replace("\r\n", "\n");
        while (text.startsWith("\n")) {
            text = text.substring(1);
        }
        if (text.isEmpty()) {
            return null;
        }
        int headerEnd = text.indexOf("\n\n");
        String head = headerEnd < 0 ? text : text.substring(0, headerEnd);
        String body = headerEnd < 0 ? "" : text.substring(headerEnd + 2);
        String[] lines = head.split("\n");
        Map<String, String> headers = new LinkedHashMap<>();
        for (int i = 1; i < lines.length; i++) {
            int colon = lines[i].indexOf(':');
            if (colon > 0) {
                headers.putIfAbsent(lines[i].substring(0, colon), lines[i].substring(colon + 1));
            }
        }
        return new StompFrame(lines[0].trim(), headers, body);
    }
}
