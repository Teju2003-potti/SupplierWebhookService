package com.domesly.supplierwebhook.service.enrichment;

public class LogisticsApiException extends RuntimeException {

    public enum ErrorType {
        NOT_FOUND,
        UNAUTHORIZED,
        HTTP_ERROR,
        RATE_LIMITED,
        INVALID_XML,
        TIMEOUT,
        NETWORK_ERROR
    }

    private final ErrorType errorType;

    public LogisticsApiException(ErrorType errorType, String message) {
        super(message);
        this.errorType = errorType;
    }

    public LogisticsApiException(ErrorType errorType, String message, Throwable cause) {
        super(message, cause);
        this.errorType = errorType;
    }

    public ErrorType getErrorType() {
        return errorType;
    }
}
