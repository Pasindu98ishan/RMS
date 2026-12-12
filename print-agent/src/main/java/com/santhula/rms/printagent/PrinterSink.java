package com.santhula.rms.printagent;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import javax.print.Doc;
import javax.print.DocFlavor;
import javax.print.DocPrintJob;
import javax.print.PrintService;
import javax.print.PrintServiceLookup;
import javax.print.SimpleDoc;

/** Where the ESC/POS bytes go. Throws on any printer problem, so the agent can retry and then report FAILED. */
public interface PrinterSink {

    void print(byte[] escPos) throws IOException;

    static PrinterSink from(AgentConfig config) {
        return switch (config.printerType()) {
            case "LAN" -> new Lan(config.printerHost(), config.printerPort());
            case "SYSTEM", "USB" -> new SystemPrinter(config.printerName());
            case "FILE" -> new FileSink(config.printerFile());
            default -> throw new IllegalArgumentException("printer.type must be LAN, SYSTEM (USB) or FILE, not " + config.printerType());
        };
    }

    /** A network printer: raw bytes to TCP port 9100. */
    record Lan(String host, int port) implements PrinterSink {
        @Override
        public void print(byte[] escPos) throws IOException {
            try (Socket socket = new Socket()) {
                socket.connect(new InetSocketAddress(host, port), 5000);
                socket.setSoTimeout(10000);
                OutputStream out = socket.getOutputStream();
                out.write(escPos);
                out.flush();
            }
        }
    }

    /** An installed printer (the USB receipt printer on Windows), by name, sent raw so the driver does not reformat it. */
    record SystemPrinter(String name) implements PrinterSink {
        @Override
        public void print(byte[] escPos) throws IOException {
            PrintService service = null;
            for (PrintService s : PrintServiceLookup.lookupPrintServices(DocFlavor.BYTE_ARRAY.AUTOSENSE, null)) {
                if (s.getName().equalsIgnoreCase(name)) {
                    service = s;
                }
            }
            if (service == null) {
                throw new IOException("Printer '" + name + "' is not installed on this PC");
            }
            try {
                DocPrintJob job = service.createPrintJob();
                Doc doc = new SimpleDoc(escPos, DocFlavor.BYTE_ARRAY.AUTOSENSE, null);
                job.print(doc, null);
            } catch (javax.print.PrintException e) {
                throw new IOException("Printer '" + name + "' refused the job: " + e.getMessage(), e);
            }
        }
    }

    /** Dry run: appends the bytes to a file (inspect with a hex viewer or send it to a printer later). */
    record FileSink(Path file) implements PrinterSink {
        @Override
        public void print(byte[] escPos) throws IOException {
            if (file.getParent() != null) {
                Files.createDirectories(file.getParent());
            }
            Files.write(file, escPos, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        }
    }
}
