package gov.nist.eee.validation;

import com.networknt.schema.Error;
import com.networknt.schema.path.NodePath;

public record ValidationError(Error error) {
    public String getKeyword() {
        return error.getKeyword();
    }

    public NodePath getInstanceLocation() {
        return error.getInstanceLocation();
    }

    public String getMessage() {
        var path = getInstanceLocation().toString();
        var arguments = error.getArguments();
        var message = switch (getKeyword()) {
            case "required" -> arguments[0] + ": is missing but it is required";
            case "additionalProperties" -> arguments[0]
                    + ": is not defined in the schema and the schema does not allow additional properties";
            case "notAllowed" -> arguments[0] + ": is not allowed but it is in the data";
            case "minItems" -> "there must be a minimum of " + arguments[0] + " items in the array";
            case "maxItems" -> "there must be a maximum of " + arguments[0] + " items in the array";
            case "maxLength" -> "may only be " + arguments[0] + " characters long";
            case "minProperties" -> "should have a minimum of " + arguments[0] + " properties";
            case "maxProperties" -> "may only have a maximum of " + arguments[0] + " properties";
            case "uniqueItems" -> "the items in the array must be unique";
            case "not" -> "should not be valid to the schema " + arguments[0];
            case "allOf" -> "should be valid to all the schemas " + arguments[0];
            case "anyOf" -> "should be valid to any of the schemas " + arguments[0];
            case "oneOf" -> "should be valid to one and only one schema, but " + arguments[0] + " are valid";
            case "unionType" -> arguments[0] + " found, but " + arguments[1] + " is required";
            default -> error.getMessage();
        };
        return switch (getKeyword()) {
            case "required", "additionalProperties", "notAllowed" -> path + "." + message;
            default -> path + ": " + message;
        };
    }

    @Override
    public String toString() {
        return getMessage();
    }
}
