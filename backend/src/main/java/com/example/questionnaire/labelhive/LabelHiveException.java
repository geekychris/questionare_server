package com.example.questionnaire.labelhive;

/** A LabelHive call failed. The message never contains the bearer token or a request body. */
public class LabelHiveException extends RuntimeException {
    private final int status;

    public LabelHiveException(String message, int status, Throwable cause) {
        super(message, cause);
        this.status = status;
    }

    public LabelHiveException(String message, int status) {
        this(message, status, null);
    }

    /** The HTTP status, or 0 when there was no response (timeout, connection refused). */
    public int status() {
        return status;
    }
}
