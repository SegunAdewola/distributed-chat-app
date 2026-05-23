package com.chatflow.client;

/**
 * Configuration constants for the load test client.
 *
 * <p>Tuning rationale:
 * <ul>
 *   <li>{@code MAIN_THREADS} = 512 (optimized for c5.large/c5.xlarge client EC2)</li>
 *   <li>{@code CONNECTIONS_PER_ROOM} = 26 (ceil(512/20), ensures every thread
 *       can always borrow a connection without waiting)</li>
 *   <li>Total connections: 26 x 20 = 520</li>
 * </ul>
 *
 * <p>Throughput ceiling (Little's Law):
 * <pre>
 *   c5.large  (2 vCPU): ~10ms effective round-trip -> 520/0.010 = 52,000 msg/s
 *   c5.xlarge (4 vCPU): ~7ms effective round-trip  -> 520/0.007 = 74,285 msg/s
 * </pre>
 *
 * <p>Usage:
 * <pre>
 *   java -jar chatflow-client.jar host port           # 500K messages
 *   java -jar chatflow-client.jar host port stress     # 1M messages
 *   java -Dchatflow.messages=50000 -jar chatflow-client.jar host port
 * </pre>
 */
public class Config {

    public static String  SERVER_URL;
    public static boolean STRESS_MODE = false;

    public static void initialize(String serverIp, int serverPort, boolean stressMode) {
        SERVER_URL  = "ws://" + serverIp + ":" + serverPort + "/chat/";
        STRESS_MODE = stressMode;
    }

    // -------------------------------------------------------------------------
    // Message volume
    // -------------------------------------------------------------------------

    public static final int STANDARD_MESSAGES      = 500_000;
    public static final int STRESS_TEST_MESSAGES   = 1_000_000;
    public static final int WARMUP_MESSAGES        = 32_000;

    public static int getTotalMessages() {
        String override = System.getProperty("chatflow.messages");
        if (override != null) {
            try {
                int custom = Integer.parseInt(override);
                if (custom > WARMUP_MESSAGES) {
                    return custom;
                } else {
                    System.err.printf("WARNING: chatflow.messages=%d must be > WARMUP_MESSAGES=%d, using default%n",
                            custom, WARMUP_MESSAGES);
                }
            } catch (NumberFormatException e) {
                System.err.println("WARNING: Invalid chatflow.messages value: " + override);
            }
        }
        return STRESS_MODE ? STRESS_TEST_MESSAGES : STANDARD_MESSAGES;
    }

    public static int getMainMessages() {
        return getTotalMessages() - WARMUP_MESSAGES;
    }

    public static final int QUEUE_CAPACITY = 1_000_000;

    // -------------------------------------------------------------------------
    // Thread configuration
    // -------------------------------------------------------------------------

    /** Warmup phase: 32 threads x 1,000 messages each = 32,000 messages total. */
    public static final int WARMUP_THREADS             = 32;
    public static final int MESSAGES_PER_WARMUP_THREAD = 1_000;

    /**
     * Main phase thread count.
     *
     * <p>Requires a compute-optimized
     * client EC2 instance (c5.large minimum, c5.xlarge recommended) to avoid
     * thread scheduling overhead on burstable instances (t3).
     *
     * <p>On t3.small (2 vCPU, burstable): 256 threads was already causing ~12-15ms
     * scheduling overhead per context switch, capping throughput at ~14K msg/s.
     * 512 threads on c5.xlarge (4 vCPU, consistent) reduces scheduling overhead
     * and roughly doubles effective throughput.
     */
    public static final int MAIN_THREADS = 512;

    /** Thread counts for the threading optimization sweep in the report. */
    public static final int[] THREAD_COUNTS_TO_TEST = {64, 128, 256, 512};

    // -------------------------------------------------------------------------
    // Per-room connection pool
    // -------------------------------------------------------------------------

    public static final int NUM_ROOMS = 20;

    /**
     * Persistent connections per room.
     *
     * <p>Sized as ceil(MAIN_THREADS / NUM_ROOMS) = ceil(512/20) = 26.
     * Total connections: 26 x 20 = 520.
     *
     * <p>Each connection stays permanently connected to its room. Since
     * {@code WebSocketConnection.send()} is synchronized (one message in
     * flight per connection at a time), the number of connections is the
     * hard ceiling on concurrency. More connections = more throughput,
     * linearly, until the server saturates.
     */
    public static final int CONNECTIONS_PER_ROOM = 26;

    // -------------------------------------------------------------------------
    // Retry / backoff
    // -------------------------------------------------------------------------

    public static final int MAX_RETRIES        = 5;
    public static final int INITIAL_BACKOFF_MS = 100;

    // -------------------------------------------------------------------------
    // Message generation ranges
    // -------------------------------------------------------------------------

    public static final int MIN_USER_ID = 1;
    public static final int MAX_USER_ID = 100_000;
    public static final int MIN_ROOM_ID = 1;
    public static final int MAX_ROOM_ID = 20;

    // -------------------------------------------------------------------------
    // Output
    // -------------------------------------------------------------------------

    public static final String CSV_OUTPUT_PATH = "./results/metrics.csv";
    public static final long THROUGHPUT_LOG_INTERVAL_MS = 10_000;

    // -------------------------------------------------------------------------
    // 50-message pool
    // -------------------------------------------------------------------------

    public static final String[] MESSAGE_POOL = {
        "Hello everyone!", "How are you doing?", "Great to be here!",
        "Anyone around?", "Good morning!", "Have a nice day!",
        "See you later!", "Thanks for the help!", "That's awesome!",
        "I agree with that.", "Interesting point!", "Let me think about it.",
        "Sounds good to me.", "I'm working on a project.", "How's the weather?",
        "What are you up to?", "Long time no see!", "Welcome back!",
        "Congratulations!", "Well done!", "Keep up the good work!",
        "That makes sense.", "I understand now.", "Can you explain more?",
        "This is fun!", "I'm learning a lot.", "Very helpful, thanks!",
        "Let's discuss this.", "Good idea!", "I have a question.",
        "That's hilarious!", "Made my day!", "Feeling great today!",
        "Busy day ahead.", "Almost done here.", "Taking a break.",
        "Back to work!", "Lunch time!", "Coffee break!",
        "See you tomorrow!", "Have a great weekend!", "Happy Monday!",
        "TGIF!", "Monday blues...", "Midweek already!",
        "Can't wait for the weekend!", "Time flies!", "Another day, another dollar.",
        "Stay positive!", "You got this!", "Believe in yourself!"
    };
}
