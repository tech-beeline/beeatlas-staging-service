/*
 * Copyright (c) 2024 PJSC VimpelCom
 */

package ru.beeline.staging.exception;

public class ManualRunLimitExceededException extends RuntimeException {

    public ManualRunLimitExceededException(String message) {
        super(message);
    }
}
