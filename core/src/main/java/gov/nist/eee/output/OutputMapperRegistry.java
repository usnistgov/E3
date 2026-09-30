package gov.nist.eee.output;

import gov.nist.eee.pipeline.measures.MeasureOutputMapper;
import gov.nist.eee.pipeline.optional.OptionalOutputMapper;
import gov.nist.eee.pipeline.required.RequiredOutputMapper;

import java.util.Map;

/**
 * The output mappers E3 can apply, replacing the {@link java.util.ServiceLoader} based plugin discovery. A pipeline
 * names the mapper it wants through {@link gov.nist.eee.pipeline.OutputMapper} and the class of that mapper is looked
 * up here.
 *
 * <p>All mappers are stateless, so the instances below are shared freely between concurrent requests. The map is
 * immutable for the same reason.
 */
public final class OutputMapperRegistry {
    private static final Map<Class<? extends IOutputMapper>, IOutputMapper> MAPPERS = Map.of(
            CoreMapper.class, new CoreMapper(),
            ResultOutputMapper.class, new ResultOutputMapper(),
            ResultListMapper.class, new ResultListMapper(),
            ResultNonSequenceOutputMapper.class, new ResultNonSequenceOutputMapper(),
            MeasureOutputMapper.class, new MeasureOutputMapper(),
            OptionalOutputMapper.class, new OptionalOutputMapper(),
            RequiredOutputMapper.class, new RequiredOutputMapper()
    );

    private OutputMapperRegistry() {
    }

    /**
     * All known output mappers, keyed by the class a pipeline refers to them with.
     *
     * @return An immutable map of mappers.
     */
    public static Map<Class<? extends IOutputMapper>, IOutputMapper> mappers() {
        return MAPPERS;
    }

    /**
     * Looks up a single mapper by the class a pipeline refers to it with.
     *
     * @param type The class named by a pipeline's {@link gov.nist.eee.pipeline.OutputMapper} annotation.
     * @return The mapper for the given class.
     * @throws IllegalStateException if no mapper is registered for the given class.
     */
    @SuppressWarnings("unchecked")
    public static IOutputMapper mapper(final Class<?> type) {
        var mapper = MAPPERS.get(type);

        if (mapper == null)
            throw new IllegalStateException("No output mapper is registered for " + type.getName());

        return (IOutputMapper) mapper;
    }
}
