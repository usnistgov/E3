package gov.nist.eee.web;

import gov.nist.eee.validation.error.InvalidRequestException;
import gov.nist.eee.web.api.ApiController;
import gov.nist.eee.web.exceptions.ApiTokenException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;

@RestControllerAdvice(assignableTypes = ApiController.class)
public class ExceptionTranslator {
    private static final Logger log = LoggerFactory.getLogger(ExceptionTranslator.class);

    /**
     * Exception handler for validation errors caused by method parameters @RequesParam, @PathVariable, @RequestHeader
     * annotated with javax.validation constraints.
     */
    @ExceptionHandler
    protected ResponseEntity<E3Error> handleMethodArgumentNotValidException(MethodArgumentNotValidException exception) {
        var errors = new ArrayList<String>();
        for (var error : exception.getAllErrors()) {
            errors.add("Error validation object \"" + error.getObjectName() + "\", " + Arrays.toString(error.getArguments()));
        }

        return error(HttpStatus.BAD_REQUEST, E3ErrorType.VALIDATION_ERROR, errors.toString());
    }

    @ExceptionHandler
    protected ResponseEntity<E3Error> handleJsonParseError(HttpMessageNotReadableException exception) {
        var cause = exception.getCause();
        var message = cause == null ? exception.getMessage() : cause.getMessage();
        return error(HttpStatus.BAD_REQUEST, E3ErrorType.PARSE_ERROR, message);
    }

    /**
     * Handles a request body that the shared parser could not interpret at all: not JSON, or not the shape the parser
     * expects. Without this the exception would fall through to the catch-all below and be reported as a 500, telling the
     * caller their malformed request was our fault.
     */
    @ExceptionHandler
    protected ResponseEntity<E3Error> handleInvalidRequestException(InvalidRequestException exception) {
        log.debug("Request body could not be interpreted", exception);
        return error(HttpStatus.BAD_REQUEST, E3ErrorType.PARSE_ERROR, exception.getMessage());
    }

    @ExceptionHandler
    protected ResponseEntity<E3Error> handleApiTokenException(ApiTokenException exception) {
        return error(HttpStatus.UNAUTHORIZED, E3ErrorType.API_TOKEN_ERROR, exception.getMessage());
    }

    /**
     * Handles a request that arrived without the required authorization header. A request that cannot be authenticated
     * is a client error, so it is reported as a 401 and never as a redirect to the login page.
     */
    @ExceptionHandler
    protected ResponseEntity<E3Error> handleMissingRequestHeader(MissingRequestHeaderException exception) {
        return error(HttpStatus.UNAUTHORIZED, E3ErrorType.UNAUTHORIZED_ERROR, exception.getMessage());
    }

    /**
     * Last resort handler so that no unexpected failure escapes the API as a container error page.
     */
    @ExceptionHandler
    protected ResponseEntity<E3Error> handleUnexpectedError(Exception exception) {
        log.error("Unhandled error while processing an API request", exception);
        return error(HttpStatus.INTERNAL_SERVER_ERROR, E3ErrorType.SERVER_ERROR, "Could not run E3, try again later");
    }

    private static ResponseEntity<E3Error> error(HttpStatus status, E3ErrorType type, String message) {
        return ResponseEntity.status(status).body(new E3Error(type, LocalDateTime.now(), status, message));
    }
}
