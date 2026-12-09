package com.englow3.shared.error;

/** Every missing resource answers the same code; the message says which one. */
public final class NotFoundException extends DomainException {

    public static final String CODE = "NOT_FOUND";

    public NotFoundException(String message) {
        super(CODE, message);
    }
}
