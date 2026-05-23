package com.chatflow.client.load;

import com.chatflow.client.Config;
import com.chatflow.client.model.ChatMessage;
import com.chatflow.client.model.GeneratedMessage;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Single-threaded message generator that pre-populates the shared message queue
 * before any worker threads start sending.
 *
 * <p>Generation strategy: conversation sessions of 20 messages each
 * (1 JOIN + 18 TEXT + 1 LEAVE), yielding an exact 5%/90%/5% type distribution.
 * Session count is derived from {@code totalMessages} so both standard (500K)
 * and stress (1M) modes generate the correct volume.
 */
public class MessageGenerator implements Runnable {

    private static final int MSGS_PER_SESSION  = 20;
    private static final int TEXTS_PER_SESSION = 18;

    private final BlockingQueue<GeneratedMessage> messageQueue;
    private final int                             totalMessages;
    private final AtomicLong                      messageIdCounter = new AtomicLong(1);
    private final Random                          random           = new Random();

    /**
     * @param messageQueue  Queue to fill. Must have capacity for {@code totalMessages}.
     * @param totalMessages Exact number of messages to generate.
     */
    public MessageGenerator(BlockingQueue<GeneratedMessage> messageQueue, int totalMessages) {
        this.messageQueue  = messageQueue;
        this.totalMessages = totalMessages;
    }

    @Override
    public void run() {
        System.out.printf("MessageGenerator: generating %,d messages...%n", totalMessages);
        long start = System.currentTimeMillis();
        try {
            generateSessions();
            System.out.printf("MessageGenerator: done in %d ms%n",
                    System.currentTimeMillis() - start);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            System.err.println("MessageGenerator interrupted after "
                    + (messageIdCounter.get() - 1) + " messages");
        }
    }

    private void generateSessions() throws InterruptedException {
        int sessionCount = totalMessages / MSGS_PER_SESSION;
        int logInterval  = Math.max(1, sessionCount / 10);

        // Build all messages in memory first, then shuffle to interleave rooms.
        // Without this, the queue contains 20 consecutive messages for the same room,
        // causing all worker threads to contend on one room's connection pool at a time.
        List<GeneratedMessage> allMessages = new ArrayList<>(totalMessages);

        for (int i = 0; i < sessionCount; i++) {
            int    userId   = randomInRange(Config.MIN_USER_ID, Config.MAX_USER_ID);
            int    roomId   = randomInRange(Config.MIN_ROOM_ID, Config.MAX_ROOM_ID);
            String username = "user" + userId;

            allMessages.add(buildMessage(userId, username, roomId, "JOIN"));
            for (int j = 0; j < TEXTS_PER_SESSION; j++) {
                allMessages.add(buildMessage(userId, username, roomId, "TEXT"));
            }
            allMessages.add(buildMessage(userId, username, roomId, "LEAVE"));

            if ((i + 1) % logInterval == 0 || i + 1 == sessionCount) {
                System.out.printf("MessageGenerator: %d/%d sessions (%,d/%,d messages)%n",
                        i + 1, sessionCount, (i + 1) * MSGS_PER_SESSION, totalMessages);
            }
        }

        Collections.shuffle(allMessages, random);

        for (GeneratedMessage msg : allMessages) {
            messageQueue.put(msg);
        }
    }

    private GeneratedMessage buildMessage(int userId, String username, int roomId, String type) {
        String text = Config.MESSAGE_POOL[random.nextInt(Config.MESSAGE_POOL.length)];
        ChatMessage msg = new ChatMessage(
                String.valueOf(userId), username, text, Instant.now().toString(), type);
        return new GeneratedMessage(msg, roomId, messageIdCounter.getAndIncrement());
    }

    private int randomInRange(int min, int max) {
        return random.nextInt(max - min + 1) + min;
    }
}
