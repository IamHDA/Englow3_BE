package com.englow3.shared.error;

public abstract sealed class DomainException extends RuntimeException permits NotFoundException, ConflictException,
        BadRequestException, ForbiddenException, TooManyRequestsException {

    private final String code;

    protected DomainException(String code, String message) {
        super(message);
        this.code = code;
    }

    public String getCode() {
        return code;
    }
}
