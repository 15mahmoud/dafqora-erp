package com.businessos.common;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;

/**
 * Standardized safe error payload (never leaks stack traces or SQL internals).
 */
@JsonInclude(JsonInclude.Include.NON_EMPTY)
public record ApiError(
        String code,
        String message,
        List<FieldValidationError> details
) {
    public record FieldValidationError(String field, String message) {
    }
}
