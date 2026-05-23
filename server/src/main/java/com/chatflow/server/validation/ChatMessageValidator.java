package com.chatflow.server.validation;

import com.chatflow.server.model.ChatMessage;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;

/**
 * Validates inbound {@link ChatMessage} fields against the assignment specification.
 *
 * <p>Returns a {@link ValidationResult} never throws. All constraint violations
 * are accumulated so the client receives the complete list of errors in one response
 * rather than one error per request.
 */
public class ChatMessageValidator {

    public ValidationResult validate(ChatMessage message) {
        List<String> errors = new ArrayList<>();
        errors.addAll(validateUserId(message.getUserId()));
        errors.addAll(validateUsername(message.getUsername()));
        errors.addAll(validateMessage(message.getMessage()));
        errors.addAll(validateTimestamp(message.getTimestamp()));
        errors.addAll(validateMessageType(message.getMessageType()));
        return errors.isEmpty() ? ValidationResult.success() : ValidationResult.failure(errors);
    }

    private List<String> validateUserId(String userId) {
        List<String> errors = new ArrayList<>();
        if (userId == null || userId.isEmpty()) { errors.add("userId is required"); return errors; }
        try {
            int id = Integer.parseInt(userId);
            if (id < 1 || id > 100000) errors.add("userId must be between 1 and 100000");
        } catch (NumberFormatException e) {
            errors.add("userId must be a valid number");
        }
        return errors;
    }

    private List<String> validateUsername(String username) {
        List<String> errors = new ArrayList<>();
        if (username == null || username.isEmpty()) { errors.add("username is required"); return errors; }
        if (username.length() < 3 || username.length() > 20) errors.add("username must be 3-20 characters");
        if (!username.matches("^[a-zA-Z0-9]+$")) errors.add("username must be alphanumeric");
        return errors;
    }

    private List<String> validateMessage(String message) {
        List<String> errors = new ArrayList<>();
        if (message == null || message.isEmpty()) { errors.add("message is required"); return errors; }
        if (message.length() > 500) errors.add("message must be 1-500 characters");
        return errors;
    }

    private List<String> validateTimestamp(String timestamp) {
        List<String> errors = new ArrayList<>();
        if (timestamp == null || timestamp.isEmpty()) { errors.add("timestamp is required"); return errors; }
        try {
            DateTimeFormatter.ISO_DATE_TIME.parse(timestamp);
        } catch (DateTimeParseException e) {
            errors.add("timestamp must be valid ISO-8601 format");
        }
        return errors;
    }

    private List<String> validateMessageType(String messageType) {
        List<String> errors = new ArrayList<>();
        if (messageType == null || messageType.isEmpty()) { errors.add("messageType is required"); return errors; }
        if (!messageType.equals("TEXT") && !messageType.equals("JOIN") && !messageType.equals("LEAVE"))
            errors.add("messageType must be TEXT, JOIN, or LEAVE");
        return errors;
    }
}
