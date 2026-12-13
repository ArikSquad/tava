package eu.mikart.tava.schema;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jetbrains.annotations.NotNull;

/**
 * Schema metadata for a foreign-key constraint between two entities.
 *
 * @param name constraint name
 * @param fields local field names
 * @param targetEntity referenced entity name
 * @param targetFields referenced field names
 * @param onDelete action when a referenced record is deleted
 * @param onUpdate action when a referenced record is updated
 */
public record ForeignKeyDefinition(
        @NotNull String name,
        @NotNull List<String> fields,
        @NotNull String targetEntity,
        @NotNull List<String> targetFields,
        @NotNull ReferentialAction onDelete,
        @NotNull ReferentialAction onUpdate) {
    /**
     * Validates a foreign-key definition.
     *
     * @param name constraint name
     * @param fields local field names
     * @param targetEntity referenced entity name
     * @param targetFields referenced field names
     * @param onDelete delete referential action
     * @param onUpdate update referential action
     */
    public ForeignKeyDefinition {
        if (name == null || name.isBlank()) throw new IllegalArgumentException("foreign key name is required");
        if (targetEntity == null || targetEntity.isBlank())
            throw new IllegalArgumentException("target entity is required");
        fields = List.copyOf(fields);
        targetFields = List.copyOf(targetFields);
        if (fields.isEmpty() || fields.size() != targetFields.size())
            throw new IllegalArgumentException(
                    "foreign key fields and target fields must be non-empty and match in size");
        onDelete = Objects.requireNonNullElse(onDelete, ReferentialAction.NO_ACTION);
        onUpdate = Objects.requireNonNullElse(onUpdate, ReferentialAction.NO_ACTION);
    }

    /**
     * Converts this definition into a settings map compatible with {@link EntityDefinition#settings()}.
     *
     * @return immutable map representation
     */
    public @NotNull Map<String, Object> toSettings() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("name", name);
        map.put("fields", fields);
        map.put("targetEntity", targetEntity);
        map.put("targetFields", targetFields);
        map.put("onDelete", onDelete.name());
        map.put("onUpdate", onUpdate.name());
        return Map.copyOf(map);
    }

    /**
     * Reconstructs a foreign-key definition from a settings map.
     *
     * @param map settings map produced by {@link #toSettings()}
     * @return reconstructed definition
     */
    @SuppressWarnings("unchecked")
    public static @NotNull ForeignKeyDefinition fromSettings(final @NotNull Map<?, ?> map) {
        return new ForeignKeyDefinition(
                Objects.toString(map.get("name"), ""),
                (List<String>) map.get("fields"),
                Objects.toString(map.get("targetEntity"), ""),
                (List<String>) map.get("targetFields"),
                ReferentialAction.valueOf(Objects.toString(map.get("onDelete"), ReferentialAction.NO_ACTION.name())),
                ReferentialAction.valueOf(Objects.toString(map.get("onUpdate"), ReferentialAction.NO_ACTION.name())));
    }
}
