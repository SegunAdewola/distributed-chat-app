package com.chatflow.server.validation;

import java.util.ArrayList;
import java.util.List;

/**
 * Immutable result of a {@link ChatMessageValidator#validate} call.
 *
 * <p>Lives in {@code validation/} alongside {@link ChatMessageValidator} because
 * it is the direct output of validation logic, not a domain data carrier.
 * Moving it here keeps the {@code model/} package for pure data objects
 * ({@code ChatMessage}, {@code QueueMessage}) and the {@code validation/} package
 * self-contained with its input, logic, and output.
 */
public class ValidationResult {

    private final boolean      valid;
    private final List<String> errors;

    private ValidationResult(boolean valid, List<String> errors) {
        this.valid  = valid;
        this.errors = errors;
    }

    public static ValidationResult success() {
        return new ValidationResult(true, new ArrayList<>());
    }

    public static ValidationResult failure(List<String> errors) {
        return new ValidationResult(false, errors);
    }

    public boolean      isValid()   { return valid; }
    public List<String> getErrors() { return errors; }
}
