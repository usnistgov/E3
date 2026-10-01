package gov.nist.eee.validation.error;

/**
 * Thrown when a request is well formed enough to be validated but cannot be turned into an input object, for example when
 * the body is not JSON or does not match the shape the parser expects.
 *
 * <p>Distinct from a schema violation, which is reported as a value rather than thrown: a violation means the caller sent
 * something the schema rejects, whereas this means the request could not be interpreted at all.
 */
public class InvalidRequestException extends RuntimeException {
    public InvalidRequestException(String message) {
        super(message);
    }

    public InvalidRequestException(String message, Throwable cause) {
        super(message, cause);
    }
}
