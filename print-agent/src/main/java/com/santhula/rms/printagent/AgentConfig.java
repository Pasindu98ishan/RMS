package com.santhula.rms.printagent;

import java.io.IOException;
import java.io.Reader;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Properties;
import java.util.UUID;

/**
 * The agent's settings, from a properties file (see print-agent.example.properties). The device token is a secret: the
 * file must be readable only by the service account, and the token is never logged (ADR-009).
 *
 * @param serverUrl       the RMS backend, e.g. https://rms.example.lk (the WebSocket is {serverUrl}/ws)
 * @param printerType     LAN (raw TCP, port 9100), SYSTEM (an installed printer by name, USB on Windows) or FILE (dry run)
 * @param stateFile       where the ids of printed jobs are kept, so a restart never reprints
 * @param maxAttempts     print attempts per job before it is reported FAILED (scope decision 10: 3)
 */
public record AgentConfig(URI serverUrl, UUID terminalId, String deviceToken, String printerType, String printerHost, int printerPort,
                          String printerName, Path printerFile, Path stateFile, int maxAttempts, Duration maxReconnectDelay) {

    public static AgentConfig load(Path file) throws IOException {
        Properties p = new Properties();
        try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            p.load(r);
        }
        return from(p);
    }

    public static AgentConfig from(Properties p) {
        String server = required(p, "server.url").replaceAll("/+$", "");
        return new AgentConfig(URI.create(server), UUID.fromString(required(p, "terminal.id").trim()), required(p, "device.token").trim(),
                p.getProperty("printer.type", "FILE").trim().toUpperCase(), p.getProperty("printer.host", "").trim(),
                Integer.parseInt(p.getProperty("printer.port", "9100").trim()), p.getProperty("printer.name", "").trim(),
                Path.of(p.getProperty("printer.file", "receipts.bin").trim()), Path.of(p.getProperty("state.file", "printed-jobs.txt").trim()),
                Integer.parseInt(p.getProperty("print.max-attempts", "3").trim()),
                Duration.ofSeconds(Long.parseLong(p.getProperty("reconnect.max-delay-seconds", "60").trim())));
    }

    /** ws(s)://host/ws for http(s)://host. */
    public URI webSocketUrl() {
        String s = serverUrl.toString();
        return URI.create((s.startsWith("https") ? "wss" + s.substring(5) : "ws" + s.substring(4)) + "/ws");
    }

    private static String required(Properties p, String key) {
        String v = p.getProperty(key);
        if (v == null || v.isBlank()) {
            throw new IllegalArgumentException("Missing setting '" + key + "' in the print agent config");
        }
        return v;
    }
}
