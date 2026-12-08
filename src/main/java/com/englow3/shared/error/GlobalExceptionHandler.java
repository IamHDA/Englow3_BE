package com.englow3.shared.error;

import java.util.LinkedHashMap;
import java.util.Map;

import org.hibernate.query.sqm.PathElementException;
import org.hibernate.query.sqm.UnknownPathException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.InvalidDataAccessApiUsageException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.data.core.PropertyReferenceException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

import software.amazon.awssdk.core.exception.SdkException;

import com.englow3.shared.logging.TraceIdFilter;

@RestControllerAdvice
public class GlobalExceptionHandler extends ResponseEntityExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(DomainException.class)
    public ResponseEntity<ApiErrorResponse> onDomainException(DomainException ex) {
        HttpStatus status = switch (ex) {
            case NotFoundException ignored -> HttpStatus.NOT_FOUND;
            case ConflictException ignored -> HttpStatus.CONFLICT;
            case BadRequestException ignored -> HttpStatus.BAD_REQUEST;
            case ForbiddenException ignored -> HttpStatus.FORBIDDEN;
            case TooManyRequestsException ignored -> HttpStatus.TOO_MANY_REQUESTS;
        };
        return ResponseEntity.status(status).body(error(ex.getCode(), ex.getMessage()));
    }

    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<ApiErrorResponse> onAccessDenied(AccessDeniedException ex) {
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(error("ACCESS_DENIED", "You are not allowed to perform this action"));
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<ApiErrorResponse> onDataIntegrity(DataIntegrityViolationException ex) {
        log.warn("Data integrity violation", ex);
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(error("DATA_CONFLICT", "The operation conflicts with existing data"));
    }

    @ExceptionHandler(OptimisticLockingFailureException.class)
    public ResponseEntity<ApiErrorResponse> onConcurrentUpdate(OptimisticLockingFailureException ex) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(error("CONCURRENT_UPDATE", "The resource was modified concurrently, please retry"));
    }

    @ExceptionHandler(PropertyReferenceException.class)
    public ResponseEntity<ApiErrorResponse> onUnknownSortProperty(PropertyReferenceException ex) {
        return ResponseEntity.badRequest()
                .body(error("INVALID_SORT_PROPERTY", "Cannot sort by '%s'".formatted(ex.getPropertyName())));
    }

    @ExceptionHandler(SdkException.class)
    public ResponseEntity<ApiErrorResponse> onStorageFailure(SdkException ex) {
        log.error("Object storage failure", ex);
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(error("STORAGE_UNAVAILABLE", "File storage is unavailable, please try again later"));
    }

    @ExceptionHandler(InvalidDataAccessApiUsageException.class)
    public ResponseEntity<ApiErrorResponse> onInvalidDataAccess(InvalidDataAccessApiUsageException ex) {
        for (Throwable cause = ex.getCause(); cause != null; cause = cause.getCause()) {
            if (cause instanceof UnknownPathException || cause instanceof PathElementException) {
                return ResponseEntity.badRequest().body(error("INVALID_SORT_PROPERTY", "Cannot sort by that property"));
            }
        }
        return onUnhandled(ex);
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiErrorResponse> onUnhandled(Exception ex) {
        log.error("Unhandled exception", ex);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(error("INTERNAL_ERROR", "Unexpected error"));
    }

    @Override
    protected ResponseEntity<Object> handleMethodArgumentNotValid(MethodArgumentNotValidException ex,
            HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        Map<String, String> fieldErrors = new LinkedHashMap<>();
        ex.getBindingResult().getAllErrors().forEach(err -> {
            String field = err instanceof FieldError fieldError ? fieldError.getField() : err.getObjectName();
            fieldErrors.putIfAbsent(field, err.getDefaultMessage());
        });
        ApiErrorResponse payload = ApiErrorResponse.withFields("VALIDATION_FAILED", "Some fields are invalid",
                fieldErrors, TraceIdFilter.current());
        return handleExceptionInternal(ex, payload, headers, HttpStatus.BAD_REQUEST, request);
    }

    @Override
    protected ResponseEntity<Object> handleExceptionInternal(Exception ex, Object body, HttpHeaders headers,
            HttpStatusCode statusCode, WebRequest request) {
        if (statusCode.is5xxServerError()) {
            log.error("Spring MVC exception", ex);
        } else {
            log.warn("Client error {} - {}: {}", statusCode.value(), ex.getClass().getSimpleName(), ex.getMessage());
        }
        Object payload = body instanceof ApiErrorResponse ? body : error(codeFor(statusCode), reasonFor(statusCode));
        return super.handleExceptionInternal(ex, payload, headers, statusCode, request);
    }

    private String codeFor(HttpStatusCode statusCode) {
        HttpStatus status = HttpStatus.resolve(statusCode.value());
        return status == null ? "REQUEST_FAILED" : status.name();
    }

    private String reasonFor(HttpStatusCode statusCode) {
        HttpStatus status = HttpStatus.resolve(statusCode.value());
        return status == null ? "The request could not be processed" : status.getReasonPhrase();
    }

    private ApiErrorResponse error(String code, String message) {
        return ApiErrorResponse.of(code, message, TraceIdFilter.current());
    }
}
