package com.santhula.rms.printagent;

import java.nio.file.Path;
import java.util.logging.Logger;

/**
 * Entry point: {@code java -jar print-agent.jar [config file]} (default print-agent.properties in the working directory).
 * Runs until the process is stopped (install it as a Windows service on the POS PC, see README.md).
 */
public final class PrintAgent {

    private static final Logger log = Logger.getLogger(PrintAgent.class.getName());

    private PrintAgent() {
    }

    public static void main(String[] args) throws Exception {
        AgentConfig config = AgentConfig.load(Path.of(args.length > 0 ? args[0] : "print-agent.properties"));
        log.info("RMS print agent for terminal " + config.terminalId() + ", printer " + config.printerType()
                + ("FILE".equals(config.printerType()) ? " (dry run: " + config.printerFile().toAbsolutePath() + ")" : ""));
        ServerApi server = new ServerApi.Http(config);
        JobProcessor processor = new JobProcessor(new EscPosRenderer(), PrinterSink.from(config), new PrintedJobs(config.stateFile()),
                server, config.maxAttempts(), 2000);
        AgentRunner runner = new AgentRunner(new JobStream.Stomp(config), server, processor, config.maxReconnectDelay(),
                d -> Thread.sleep(d.toMillis()));
        Runtime.getRuntime().addShutdownHook(new Thread(runner::stop));
        runner.run(0);
    }
}
