package eu.mikart.tava.schema;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * Schema metadata for a SQL {@code CHECK} constraint on an entity.
 *
 * @param name optional constraint name, or {@code null} when unnamed
 * @param expression SQL boolean check expression
 */
public record CheckDefinition(
        @Nullable String name, @NotNull String expression) {
    /**
     * Validates a check constraint definition.
     *
     * @param name optional constraint name
     * @param expression SQL check expression
     */
    public CheckDefinition {
        if (name != null && name.isBlank()) name = null;
        if (expression == null || expression.isBlank())
            throw new IllegalArgumentException("check expression is required");
    }

    /**
     * Converts this definition into a settings map compatible with {@link EntityDefinition#settings()}.
     *
     * @return immutable map representation
     */
    public @NotNull Map<String, Object> toSettings() {
        Map<String, Object> map = new LinkedHashMap<>();
        if (name != null) map.put("name", name);
        map.put("expression", expression);
        return Map.copyOf(map);
    }

    /**
     * Reconstructs a check definition from a settings map.
     *
     * @param map settings map produced by {@link #toSettings()}
     * @return reconstructed definition
     */
    public static @NotNull CheckDefinition fromSettings(final @NotNull Map<?, ?> map) {
        Object rawName = map.get("name");
        return new CheckDefinition(
                rawName == null ? null : rawName.toString(), Objects.toString(map.get("expression"), ""));
    }
}
