package com.kilogram.backendcore.exception;

/** Authenticated user may not modify/delete a resource owned by someone else -> HTTP 403. */
public class ForbiddenException extends RuntimeException {
    public ForbiddenException(String message) {
        super(message);
    }
}
