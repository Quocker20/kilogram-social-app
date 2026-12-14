package com.kilogram.backendcore.exception;

/** Resource does not exist (or is hidden, e.g. owner deactivated) -> HTTP 404. */
public class NotFoundException extends RuntimeException {
    public NotFoundException(String message) {
        super(message);
    }
}
