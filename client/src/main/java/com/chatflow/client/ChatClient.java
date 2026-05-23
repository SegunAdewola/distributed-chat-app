package com.chatflow.client;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import com.chatflow.client.connection.RoomAwareConnectionPool;
import com.chatflow.client.load.MessageGenerator;
import com.chatflow.client.load.WorkerThread;
import com.chatflow.client.metrics.PerformanceMetrics;
import com.chatflow.client.model.GeneratedMessage;

/**
 * Main orchestrator for the load test client.
 *
 * <p>Usage:
 * <pre>
 *   java -jar chatclient-v2.jar &lt;server-ip-or-dns&gt; &lt;port&gt; [stress]
 *
 *   java -jar chatclient-v2.jar localhost 8080
 *   java -jar chatclient-v2.jar 54.x.x.x 8080
 *   java -jar chatclient-v2.jar chatflow-alb-xxx.elb.amazonaws.com 80 stress
 * </pre>
 *
 * <p>Phases:
 * <ol>
 *   <li>Pre-generate all messages into a queue (single generator thread).</li>
 *   <li>Warmup 32 threads × 1,000 messages.</li>
 *   <li>Main 256 threads send the remaining messages.</li>
 * </ol>
 */
public class ChatClient {

    public static void main(String[] args) {
        if (!validateArguments(args)) { printUsage(); System.exit(1); }

        String serverHost = args[0];
        int serverPort = Integer.parseInt(args[1]);
        boolean stressMode = args.length == 3 && "stress".equalsIgnoreCase(args[2]);
        Config.initialize(serverHost, serverPort, stressMode);

        printConfiguration();
        printLittlesLawPredictions();

        BlockingQueue<GeneratedMessage> messageQueue =
                new LinkedBlockingQueue<>(Config.QUEUE_CAPACITY);
        PerformanceMetrics      metrics        = new PerformanceMetrics();
        RoomAwareConnectionPool connectionPool =
                new RoomAwareConnectionPool(metrics, Config.CONNECTIONS_PER_ROOM, serverHost, serverPort);

        try {
            runLoadTest(messageQueue, connectionPool, metrics);
        } finally {
            connectionPool.shutdown();
        }
    }

    // -------------------------------------------------------------------------
    // Load test orchestration
    // -------------------------------------------------------------------------

    private static void runLoadTest(BlockingQueue<GeneratedMessage> messageQueue,
                                    RoomAwareConnectionPool connectionPool,
                                    PerformanceMetrics metrics) {
        preGenerateMessages(messageQueue);

        metrics.start();
        ScheduledExecutorService logger = startThroughputLogger(metrics);

        try {
            runWarmupPhase(messageQueue, connectionPool, metrics);
            metrics.markWarmupComplete();
            metrics.printWarmupSummary();
            runMainPhase(messageQueue, connectionPool, metrics);
        } finally {
            logger.shutdownNow();
        }

        metrics.end();
        metrics.writeLatencyRecordsToCsv();
        metrics.printFinalSummary();
    }

    private static void preGenerateMessages(BlockingQueue<GeneratedMessage> messageQueue) {
        int total = Config.getTotalMessages();
        System.out.println("\n" + "=".repeat(60));
        System.out.printf("PRE-GENERATING %,d MESSAGES%n", total);
        System.out.println("=".repeat(60));

        Thread t = new Thread(new MessageGenerator(messageQueue, total), "MessageGenerator");
        t.start();
        try { t.join(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }

        System.out.printf("Queue filled: %,d messages ready%n", messageQueue.size());
        System.out.println("=".repeat(60) + "\n");
    }

    private static void runWarmupPhase(BlockingQueue<GeneratedMessage> messageQueue,
                                       RoomAwareConnectionPool connectionPool,
                                       PerformanceMetrics metrics) {
        System.out.println("=".repeat(60));
        System.out.printf("WARMUP %d threads × %d messages = %,d total%n",
                Config.WARMUP_THREADS, Config.MESSAGES_PER_WARMUP_THREAD, Config.WARMUP_MESSAGES);
        System.out.println("=".repeat(60));

        List<Thread> threads = new ArrayList<>();
        for (int i = 0; i < Config.WARMUP_THREADS; i++) {
            WorkerThread w = new WorkerThread(messageQueue, connectionPool, metrics,
                    Config.MESSAGES_PER_WARMUP_THREAD, "Warmup-" + i);
            Thread t = new Thread(w, "Warmup-" + i);
            threads.add(t);
            t.start();
        }
        joinAll(threads, "warmup");
    }

    private static void runMainPhase(BlockingQueue<GeneratedMessage> messageQueue,
                                     RoomAwareConnectionPool connectionPool,
                                     PerformanceMetrics metrics) {
        int mainMessages = Config.getMainMessages();
        int perThread    = mainMessages / Config.MAIN_THREADS;
        int extra        = mainMessages % Config.MAIN_THREADS;

        System.out.println("=".repeat(60));
        System.out.printf("MAIN %d threads, %,d messages%n", Config.MAIN_THREADS, mainMessages);
        System.out.println("=".repeat(60));

        List<Thread> threads = new ArrayList<>();
        for (int i = 0; i < Config.MAIN_THREADS; i++) {
            int count = perThread + (i < extra ? 1 : 0);
            WorkerThread w = new WorkerThread(messageQueue, connectionPool, metrics, count, "Main-" + i);
            Thread t = new Thread(w, "Main-" + i);
            threads.add(t);
            t.start();
        }
        joinAll(threads, "main");
    }

    // -------------------------------------------------------------------------
    // Background throughput logger
    // -------------------------------------------------------------------------

    private static ScheduledExecutorService startThroughputLogger(PerformanceMetrics metrics) {
        ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "throughput-logger");
            t.setDaemon(true);
            return t;
        });
        executor.scheduleAtFixedRate(
                () -> System.out.println(metrics.logSnapshot()),
                Config.THROUGHPUT_LOG_INTERVAL_MS,
                Config.THROUGHPUT_LOG_INTERVAL_MS,
                TimeUnit.MILLISECONDS);
        return executor;
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private static void joinAll(List<Thread> threads, String phase) {
        for (Thread t : threads) {
            try { t.join(); } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                System.err.println("Interrupted waiting for " + phase + " threads");
                return;
            }
        }
        System.out.printf("%s phase: all %d threads done%n%n", phase, threads.size());
    }

    private static boolean validateArguments(String[] args) {
        if (args.length < 2 || args.length > 3) return false;
        if (!isValidPort(args[1])) return false;
        return args.length != 3 || "stress".equalsIgnoreCase(args[2]);
    }

    /** Returns true if {@code s} parses as a valid integer (used for port validation). */
    private static boolean isValidPort(String s) {
        try {
            Integer.parseInt(s);
            return true;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    private static void printUsage() {
        System.err.println("Usage: java -jar chatclient-v2.jar <server-ip-or-dns> <port> [stress]");
        System.err.println("  java -jar chatclient-v2.jar localhost 8080");
        System.err.println("  java -jar chatclient-v2.jar chatflow-alb-xxx.elb.amazonaws.com 80 stress");
    }

    private static void printConfiguration() {
        System.out.println("\n" + "=".repeat(60));
        System.out.println("ChatFlow Load Testing Client v2"
                + (Config.STRESS_MODE ? " [STRESS]" : ""));
        System.out.println("=".repeat(60));
        System.out.println("Server URL:             " + Config.SERVER_URL);
        System.out.printf("Total messages:         %,d%n",  Config.getTotalMessages());
        System.out.printf("  Warmup:               %,d  (%d threads × %d msgs)%n",
                Config.WARMUP_MESSAGES, Config.WARMUP_THREADS, Config.MESSAGES_PER_WARMUP_THREAD);
        System.out.printf("  Main:                 %,d  (%d threads)%n",
                Config.getMainMessages(), Config.MAIN_THREADS);
        System.out.printf("Rooms:                  %d%n",   Config.NUM_ROOMS);
        System.out.printf("Connections per room:   %d%n",   Config.CONNECTIONS_PER_ROOM);
        System.out.printf("Total connections:      %d%n",   Config.NUM_ROOMS * Config.CONNECTIONS_PER_ROOM);
        System.out.println("CSV output:             " + Config.CSV_OUTPUT_PATH);
        System.out.println("=".repeat(60) + "\n");
    }

    private static void printLittlesLawPredictions() {
        double w = 0.025;
        int    connections = Config.NUM_ROOMS * Config.CONNECTIONS_PER_ROOM;
        System.out.println("LITTLE'S LAW PREDICTIONS (W ≈ 25ms estimated ACK latency):");
        System.out.printf("  Thread ceiling:     %.0f msg/s  (%d / %.3fs)%n",
                Config.MAIN_THREADS / w, Config.MAIN_THREADS, w);
        System.out.printf("  Connection ceiling: %.0f msg/s  (%d / %.3fs)%n",
                connections / w, connections, w);
        System.out.println("  (compare against measured throughput in the final summary)");
        System.out.println();
    }
}
