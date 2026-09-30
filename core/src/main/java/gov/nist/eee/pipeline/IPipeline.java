package gov.nist.eee.pipeline;

import gov.nist.eee.object.input.Input;
import nz.sodium.Cell;
import nz.sodium.Stream;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public interface IPipeline<P> {
    /**
     * Configures any member variables that can be derived from the main input stream.
     *
     * @param sInput     the main input stream which contains Input objects.
     */
    void setup(final Stream<Input> sInput);
}
