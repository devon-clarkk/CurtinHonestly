package com.curtinhonestly.backend.resource;

import com.curtinhonestly.backend.dto.ErrorResponse;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Pure unit test: malformed parameters are the caller's mistake and map to a 400
 * naming the parameter, never a 500 from the catch-all, and never echo the value.
 */
class GlobalExceptionHandlerBadInputTest {

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

    @Test
    void typeMismatchMapsTo400WithoutEchoingTheValue() {
        MethodArgumentTypeMismatchException ex = new MethodArgumentTypeMismatchException(
                "<script>", Integer.class, "level", null, new NumberFormatException());

        ResponseEntity<ErrorResponse> response = handler.handleTypeMismatch(ex);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().error()).isEqualTo("Invalid value for parameter 'level'.")
                .doesNotContain("<script>");
    }

    @Test
    void missingParameterMapsTo400() {
        ResponseEntity<ErrorResponse> response =
                handler.handleMissingParameter(new MissingServletRequestParameterException("code", "String"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }
}
