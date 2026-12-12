package com.santhula.rms.printagent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The print agent (P1-BILL-05, P1-BILL-07, ADR-003, ADR-009, m1.3-scope.md decisions 8-10). */
class PrintAgentTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @TempDir
    Path dir;

    /** A test receipt like the server builds: 48 columns, header, two columns, a rule, cut, drawer kick. */
    private static JsonNode document() throws IOException {
        return JSON.readTree("""
                {"version":1,"width":48,"elements":[
                  {"type":"TEXT","text":"TEST RECEIPT","align":"CENTER","bold":true,"large":true},
                  {"type":"TEXT","text":"Santhula Hotel","align":"CENTER"},
                  {"type":"RULE","char":"="},
                  {"type":"COLUMNS","left":"2 x Chicken Fried Rice","right":"1,700.00"},
                  {"type":"COLUMNS","left":"TOTAL","right":"2,029.50","bold":true},
                  {"type":"FEED","lines":3},
                  {"type":"CUT"},
                  {"type":"DRAWER_KICK"},
                  {"type":"SOMETHING_NEW"}
                ]}""");
    }

    private static JsonNode job(String id) throws IOException {
        return JSON.createObjectNode().put("id", id).set("document", document());
    }

    /** A printer that records what it got, failing the first {@code failures} times. */
    static final class FakePrinter implements PrinterSink {
        final List<byte[]> printed = new CopyOnWriteArrayList<>();
        int failures;

        FakePrinter(int failures) {
            this.failures = failures;
        }

        @Override
        public void print(byte[] escPos) throws IOException {
            if (failures-- > 0) {
                throw new IOException("Paper out");
            }
            printed.add(escPos);
        }
    }

    /** A server that records acks and has a fixed list of waiting jobs. */
    static final class FakeServer implements ServerApi {
        final List<String> acks = new CopyOnWriteArrayList<>();
        final List<JsonNode> waiting = new ArrayList<>();

        @Override
        public List<JsonNode> waitingJobs() {
            return waiting;
        }

        @Override
        public void ack(String jobId, boolean printed, String error) {
            acks.add(jobId + ":" + (printed ? "PRINTED" : "FAILED:" + error));
        }
    }

    // ------------------------------------------------------------------ ESC/POS bytes

    @Test
    void P1_BILL_07_rendersEscPosFor80mm_48Columns_boldLarge_cutAndDrawerKick() throws Exception {
        byte[] bytes = new EscPosRenderer().render(document());
        String text = new String(bytes, StandardCharsets.ISO_8859_1);
        assertThat(bytes[0]).isEqualTo((byte) 0x1B);
        assertThat(bytes[1]).isEqualTo((byte) 0x40);                                   // ESC @ initialise
        assertThat(text).contains("\u001Ba\u0001");                                    // centre
        assertThat(text).contains("\u001BE\u0001").contains("\u001BE\u0000");          // bold on / off
        assertThat(text).contains("\u001D!\u0011").contains("\u001D!\u0000");          // double size on / off
        assertThat(text).contains("=".repeat(48) + "\n");                               // a 48-column rule
        String row = "2 x Chicken Fried Rice" + " ".repeat(48 - 22 - 8) + "1,700.00";
        assertThat(row).hasSize(48);
        assertThat(text).contains(row + "\n");
        assertThat(text).contains("\u001Bd\u0003");                                    // feed 3
        int cut = indexOf(bytes, EscPosRenderer.CUT);
        int kick = indexOf(bytes, EscPosRenderer.DRAWER_KICK);
        assertThat(cut).isPositive();
        assertThat(kick).isGreaterThan(cut);                                          // decision 14: cut, then drawer kick
    }

    @Test
    void columnsAndWrapping_neverExceedTheWidth_nonAsciiBecomesAQuestionMark() {
        assertThat(EscPosRenderer.columns("A very long item name that does not fit at all on one line", "12,345.00", 48)).hasSize(48)
                .endsWith(" 12,345.00");
        assertThat(EscPosRenderer.wrap("Thank you for dining with us at Santhula Hotel Netolpitiya", 24))
                .allSatisfy(l -> assertThat(l.length()).isLessThanOrEqualTo(24));
        assertThat(new String(EscPosRenderer.ascii("Café"), StandardCharsets.US_ASCII)).isEqualTo("Caf?");
    }

    // ------------------------------------------------------------------ once only, retries, failure report

    @Test
    void P1_BILL_05_aRepeatedJobIdPrintsOnce_evenAfterARestart() throws Exception {
        Path state = dir.resolve("printed.txt");
        FakePrinter printer = new FakePrinter(0);
        FakeServer server = new FakeServer();
        JobProcessor processor = new JobProcessor(new EscPosRenderer(), printer, new PrintedJobs(state), server, 3, 0);
        assertThat(processor.handle(job("job-1"))).isTrue();
        assertThat(processor.handle(job("job-1"))).isFalse();   // re-sent by the server: skipped
        assertThat(printer.printed).hasSize(1);

        JobProcessor afterRestart = new JobProcessor(new EscPosRenderer(), printer, new PrintedJobs(state), server, 3, 0);
        assertThat(afterRestart.handle(job("job-1"))).isFalse();
        assertThat(printer.printed).hasSize(1);
        assertThat(server.acks).containsExactly("job-1:PRINTED", "job-1:PRINTED", "job-1:PRINTED");   // re-acked so the server knows
    }

    @Test
    void P1_BILL_05_printerFailure_retriedThreeTimes_thenReportedFailedWithTheError() throws Exception {
        FakeServer server = new FakeServer();
        FakePrinter flaky = new FakePrinter(2);
        JobProcessor processor = new JobProcessor(new EscPosRenderer(), flaky, new PrintedJobs(dir.resolve("a.txt")), server, 3, 0);
        assertThat(processor.handle(job("job-2"))).isTrue();   // third attempt works
        assertThat(server.acks).containsExactly("job-2:PRINTED");

        FakePrinter dead = new FakePrinter(99);
        JobProcessor failing = new JobProcessor(new EscPosRenderer(), dead, new PrintedJobs(dir.resolve("b.txt")), server, 3, 0);
        assertThat(failing.handle(job("job-3"))).isFalse();
        assertThat(server.acks).contains("job-3:FAILED:Paper out");
        assertThat(dead.failures).isEqualTo(96);   // exactly 3 attempts
    }

    @Test
    void printedIds_areBounded_andSurviveARestart() throws Exception {
        Path state = dir.resolve("ids.txt");
        PrintedJobs ids = new PrintedJobs(state);
        for (int i = 0; i < PrintedJobs.KEEP + 10; i++) {
            ids.add("j" + i);
        }
        PrintedJobs reloaded = new PrintedJobs(state);
        assertThat(reloaded.size()).isEqualTo(PrintedJobs.KEEP);
        assertThat(reloaded.contains("j0")).isFalse();
        assertThat(reloaded.contains("j" + (PrintedJobs.KEEP + 9))).isTrue();
    }

    // ------------------------------------------------------------------ reconnect, catch-up

    @Test
    void reconnectsAfterADrop_catchesUpOnWaitingJobs_andPrintsLiveJobs() throws Exception {
        FakePrinter printer = new FakePrinter(0);
        FakeServer server = new FakeServer();
        server.waiting.add(job("queued-while-away"));
        JobProcessor processor = new JobProcessor(new EscPosRenderer(), printer, new PrintedJobs(dir.resolve("c.txt")), server, 3, 0);
        List<Duration> waits = new ArrayList<>();
        int[] calls = {0};
        JobStream stream = (onJob, onConnected) -> {
            calls[0]++;
            if (calls[0] == 1) {
                throw new IOException("Connection refused");   // the server is down
            }
            onConnected.run();
            onJob.accept(job("live-1"));
            onJob.accept(job("queued-while-away"));            // the server re-sends it too: printed once
            throw new IOException("Network dropped");
        };
        AgentRunner runner = new AgentRunner(stream, server, processor, Duration.ofSeconds(60), waits::add);
        runner.run(2);
        runner.drain();
        assertThat(calls[0]).isEqualTo(2);
        assertThat(printer.printed).hasSize(2);
        assertThat(waits).containsExactly(Duration.ofSeconds(2), Duration.ofSeconds(1));   // backoff, then reset after a good connection
        assertThat(runner.delay(10)).isEqualTo(Duration.ofSeconds(60));
    }

    // ------------------------------------------------------------------ STOMP frames, config, dry run

    @Test
    void stompFrames_serializeAndParse() {
        StompFrame connect = new StompFrame("CONNECT", Map.of("accept-version", "1.2"), "");
        assertThat(connect.serialize()).isEqualTo("CONNECT\naccept-version:1.2\n\n\u0000");
        StompFrame msg = StompFrame.parse("MESSAGE\ndestination:/topic/print.x\nsubscription:print-0\n\n{\"event\":\"PRINT_JOB\"}\u0000");
        assertThat(msg.command()).isEqualTo("MESSAGE");
        assertThat(msg.headers()).containsEntry("destination", "/topic/print.x");
        assertThat(msg.body()).isEqualTo("{\"event\":\"PRINT_JOB\"}");
        assertThat(StompFrame.parse("\n")).isNull();
    }

    @Test
    void config_andTheDryRunFileSink() throws Exception {
        Properties p = new Properties();
        p.setProperty("server.url", "https://rms.example.lk/");
        p.setProperty("terminal.id", "8b0f3c1e-5d7a-4a43-9a51-2f0f0d0c7d11");
        p.setProperty("device.token", "secret");
        p.setProperty("printer.type", "file");
        p.setProperty("printer.file", dir.resolve("out/receipts.bin").toString());
        AgentConfig config = AgentConfig.from(p);
        assertThat(config.webSocketUrl().toString()).isEqualTo("wss://rms.example.lk/ws");
        assertThat(config.maxAttempts()).isEqualTo(3);
        PrinterSink sink = PrinterSink.from(config);
        byte[] bytes = new EscPosRenderer().render(document());
        sink.print(bytes);
        sink.print(bytes);
        assertThat(Files.readAllBytes(config.printerFile())).hasSize(bytes.length * 2);
        p.remove("device.token");
        assertThatThrownBy(() -> AgentConfig.from(p)).hasMessageContaining("device.token");
    }

    private static int indexOf(byte[] haystack, byte[] needle) {
        outer:
        for (int i = 0; i <= haystack.length - needle.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (haystack[i + j] != needle[j]) {
                    continue outer;
                }
            }
            return i;
        }
        return -1;
    }

    @SuppressWarnings("unused")
    private static String hex(byte[] b) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte x : b) {
            out.writeBytes(String.format("%02x ", x).getBytes(StandardCharsets.US_ASCII));
        }
        return out.toString(StandardCharsets.US_ASCII);
    }
}
