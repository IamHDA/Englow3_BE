package com.englow3.shared.error;

/** Every refusal answers the same code; the message says why. */
public final class ForbiddenException extends DomainException {

    public static final String CODE = "ACCESS_DENIED";

    public ForbiddenException(String message) {
        super(CODE, message);
    }
}
