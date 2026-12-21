package eu.mikart.tava.schema;

import eu.mikart.tava.query.Sort;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Range;

/** Builds an entity definition from field, index, and adapter-setting declarations. */
public final class EntityBuilder {
    private final String name;
    private final List<FieldDefinition> fields = new ArrayList<>();
    private final List<FieldBuilder> fluentFields = new ArrayList<>();
    private final List<IndexDefinition> indexes = new ArrayList<>();
    private final List<Map<String, Object>> foreignKeys = new ArrayList<>();
    private final List<Map<String, Object>> checks = new ArrayList<>();
    private final Map<String, Object> settings = new LinkedHashMap<>();

    /**
     * Creates a builder for an entity.
     *
     * @param name storage name of the entity
     */
    public EntityBuilder(String name) {
        this.name = name;
    }

    /**
     * Adds a field with an explicit type and nullability.
     *
     * @param name field name
     * @param type field type
     * @param nullable whether the field may contain {@code null}
     * @return this entity builder
     * @throws IllegalArgumentException if the field name or type is invalid
     */
    public EntityBuilder field(String name, FieldType type, boolean nullable) {
        fields.add(new FieldDefinition(name, type, nullable, false, false, GeneratedValue.NONE, Map.of()));
        return this;
    }

    /**
     * Starts a UUID field.
     *
     * @param name field name
     * @return builder for the field
     */
    public FieldBuilder uuid(String name) {
        return field(name, FieldType.of(LogicalType.UUID));
    }

    /**
     * Starts a string field.
     *
     * @param name field name
     * @return builder for the field
     */
    public FieldBuilder string(String name) {
        return field(name, FieldType.of(LogicalType.STRING));
    }

    /**
     * Starts a text field.
     *
     * @param name field name
     * @return builder for the field
     */
    public FieldBuilder text(String name) {
        return field(name, FieldType.of(LogicalType.TEXT));
    }

    /**
     * Starts a 32-bit integer field.
     *
     * @param name field name
     * @return builder for the field
     */
    public FieldBuilder integer(String name) {
        return field(name, FieldType.of(LogicalType.INT32));
    }

    /**
     * Alias for {@link #integer(String)}.
     *
     * @param name field name
     * @return builder for the field
     */
    public FieldBuilder int32(String name) {
        return integer(name);
    }

    /**
     * Starts a 64-bit integer field.
     *
     * @param name field name
     * @return builder for the field
     */
    public FieldBuilder longInteger(String name) {
        return field(name, FieldType.of(LogicalType.INT64));
    }

    /**
     * Starts a 64-bit floating-point field.
     *
     * @param name field name
     * @return builder for the field
     */
    public FieldBuilder doublePrecision(String name) {
        return field(name, FieldType.of(LogicalType.FLOAT64));
    }

    /**
     * Starts a decimal field with the given precision and scale.
     *
     * @param name field name
     * @param precision maximum number of decimal digits
     * @param scale number of digits after the decimal point
     * @return builder for the field
     * @throws IllegalArgumentException if the precision or scale is invalid
     */
    public FieldBuilder decimal(
            String name,
            @Range(from = 1, to = Integer.MAX_VALUE) int precision,
            @Range(from = 0, to = Integer.MAX_VALUE) int scale) {
        return field(name, FieldType.decimal(precision, scale));
    }

    /**
     * Starts a boolean field.
     *
     * @param name field name
     * @return builder for the field
     */
    public FieldBuilder bool(String name) {
        return field(name, FieldType.of(LogicalType.BOOLEAN));
    }

    /**
     * Starts an instant field.
     *
     * @param name field name
     * @return builder for the field
     */
    public FieldBuilder instant(String name) {
        return field(name, FieldType.of(LogicalType.INSTANT));
    }

    /**
     * Starts a local-date field.
     *
     * @param name field name
     * @return builder for the field
     */
    public FieldBuilder localDate(String name) {
        return field(name, FieldType.of(LogicalType.LOCAL_DATE));
    }

    /**
     * Starts a binary field.
     *
     * @param name field name
     * @return builder for the field
     */
    public FieldBuilder binary(String name) {
        return field(name, FieldType.of(LogicalType.BINARY));
    }

    /**
     * Starts a field with the given type.
     *
     * @param name field name
     * @param type field type
     * @return builder for the field
     */
    public FieldBuilder field(String name, FieldType type) {
        FieldBuilder field = new FieldBuilder(this, name, type);
        fluentFields.add(field);
        return field;
    }

    /**
     * Adds a complete field definition.
     *
     * @param field field definition to add
     * @return this entity builder
     */
    public EntityBuilder field(FieldDefinition field) {
        fields.add(field);
        return this;
    }

    /**
     * Adds an index over the named fields.
     *
     * @param name index name
     * @param unique whether the index enforces uniqueness
     * @param fields indexed field names
     * @return this entity builder
     * @throws IllegalArgumentException if the index name or fields are invalid
     */
    public EntityBuilder index(String name, boolean unique, String... fields) {
        indexes.add(new IndexDefinition(name, List.of(fields), unique, Map.of()));
        return this;
    }

    /**
     * Adds a complete index definition.
     *
     * @param index index definition
     * @return this entity builder
     */
    public EntityBuilder index(IndexDefinition index) {
        indexes.add(Objects.requireNonNull(index, "index"));
        return this;
    }

    /**
     * Adds an index configured with per-column sort directions and collations.
     *
     * @param name index name
     * @param unique whether the index enforces uniqueness
     * @param config callback configuring the index columns
     * @return this entity builder
     */
    public EntityBuilder index(String name, boolean unique, Consumer<IndexBuilder> config) {
        IndexBuilder builder = new IndexBuilder(name, unique);
        Objects.requireNonNull(config, "config").accept(builder);
        indexes.add(builder.build());
        return this;
    }

    /**
     * Adds a foreign-key constraint.
     *
     * @param foreignKey foreign-key definition
     * @return this entity builder
     */
    public EntityBuilder foreignKey(ForeignKeyDefinition foreignKey) {
        foreignKeys.add(Objects.requireNonNull(foreignKey, "foreignKey").toSettings());
        return this;
    }

    /**
     * Adds a foreign-key constraint.
     *
     * @param name constraint name
     * @param fields local field names
     * @param targetEntity referenced entity name
     * @param targetFields referenced field names
     * @param onDelete action when referenced record is deleted
     * @param onUpdate action when referenced record is updated
     * @return this entity builder
     */
    public EntityBuilder foreignKey(
            String name,
            List<String> fields,
            String targetEntity,
            List<String> targetFields,
            ReferentialAction onDelete,
            ReferentialAction onUpdate) {
        return foreignKey(new ForeignKeyDefinition(name, fields, targetEntity, targetFields, onDelete, onUpdate));
    }

    /**
     * Adds an unnamed SQL {@code CHECK} constraint.
     *
     * @param expression SQL check expression
     * @return this entity builder
     */
    public EntityBuilder check(String expression) {
        return check(null, expression);
    }

    /**
     * Adds a SQL {@code CHECK} constraint.
     *
     * @param name optional constraint name
     * @param expression SQL check expression
     * @return this entity builder
     */
    public EntityBuilder check(@Nullable String name, String expression) {
        checks.add(new CheckDefinition(name, expression).toSettings());
        return this;
    }

    /**
     * Sets dialect-specific table options appended to {@code CREATE TABLE}.
     *
     * @param options SQL table options fragment
     * @return this entity builder
     */
    public EntityBuilder tableOptions(String options) {
        settings.put(EntityDefinition.SETTING_TABLE_OPTIONS, Objects.requireNonNull(options, "options"));
        return this;
    }

    /**
     * Adds an adapter-specific entity setting.
     *
     * @param key setting name
     * @param value setting value
     * @return this entity builder
     */
    public EntityBuilder setting(String key, Object value) {
        settings.put(key, value);
        return this;
    }

    /**
     * Creates the entity definition, including all fields configured on this builder.
     *
     * @return immutable entity definition
     * @throws IllegalArgumentException if the entity definition contains invalid or duplicate fields
     */
    public EntityDefinition build() {
        List<FieldDefinition> definitions = new ArrayList<>(fields);
        fluentFields.stream().map(FieldBuilder::build).forEach(definitions::add);
        Map<String, Object> allSettings = new LinkedHashMap<>(settings);
        if (!foreignKeys.isEmpty()) allSettings.put(EntityDefinition.SETTING_FOREIGN_KEYS, List.copyOf(foreignKeys));
        if (!checks.isEmpty()) allSettings.put(EntityDefinition.SETTING_CHECKS, List.copyOf(checks));
        return new EntityDefinition(name, definitions, indexes, allSettings);
    }

    /** Configures columns, sort directions, and collations for an index. */
    public static final class IndexBuilder {
        private final String name;
        private final boolean unique;
        private final List<String> fields = new ArrayList<>();
        private final Map<String, Object> settings = new LinkedHashMap<>();

        private IndexBuilder(String name, boolean unique) {
            this.name = name;
            this.unique = unique;
        }

        /**
         * Adds an ascending column to the index.
         *
         * @param field field name
         * @return this builder
         */
        public IndexBuilder column(String field) {
            return column(field, Sort.Direction.ASC, null);
        }

        /**
         * Adds a column with an explicit sort direction.
         *
         * @param field field name
         * @param direction sort direction
         * @return this builder
         */
        public IndexBuilder column(String field, Sort.Direction direction) {
            return column(field, direction, null);
        }

        /**
         * Adds a column with an explicit sort direction and collation.
         *
         * @param field field name
         * @param direction sort direction
         * @param collation optional collation name, or {@code null}
         * @return this builder
         */
        public IndexBuilder column(String field, Sort.Direction direction, @Nullable String collation) {
            Objects.requireNonNull(field, "field");
            Objects.requireNonNull(direction, "direction");
            fields.add(field);
            if (direction == Sort.Direction.DESC) {
                settings.put(IndexDefinition.DIRECTION_PREFIX + field, direction.name());
            }
            if (collation != null && !collation.isBlank()) {
                settings.put(IndexDefinition.COLLATION_PREFIX + field, collation);
            }
            return this;
        }

        /**
         * Adds a functional/expression index entry bound to a logical field name.
         *
         * @param field field name identifying this index entry
         * @param expression SQL expression (for example {@code "LOWER(player_name)"})
         * @return this builder
         */
        public IndexBuilder expression(String field, String expression) {
            Objects.requireNonNull(field, "field");
            Objects.requireNonNull(expression, "expression");
            if (expression.isBlank()) throw new IllegalArgumentException("index expression must not be blank");
            fields.add(field);
            settings.put(IndexDefinition.EXPRESSION_PREFIX + field, expression);
            return this;
        }

        private IndexDefinition build() {
            return new IndexDefinition(name, fields, unique, settings);
        }
    }

    /** Configures one field before it is included in its entity definition. */
    public static final class FieldBuilder {
        private final EntityBuilder entity;
        private final String name;
        private FieldType type;
        private boolean nullable = true;
        private boolean identity;
        private boolean unique;
        private GeneratedValue generated = GeneratedValue.NONE;
        private final Map<String, Object> settings = new LinkedHashMap<>();

        private FieldBuilder(EntityBuilder entity, String name, FieldType type) {
            this.entity = entity;
            this.name = name;
            this.type = type;
        }

        /**
         * Makes the field required.
         *
         * @return this field builder
         */
        public FieldBuilder required() {
            return notNull();
        }

        /**
         * Disallows {@code null} values for the field.
         *
         * @return this field builder
         */
        public FieldBuilder notNull() {
            nullable = false;
            return this;
        }

        /**
         * Allows {@code null} values for the field.
         *
         * @return this field builder
         */
        public FieldBuilder nullable() {
            nullable = true;
            return this;
        }

        /**
         * Marks the field as part of the entity identity and makes it non-nullable.
         *
         * @return this field builder
         */
        public FieldBuilder identity() {
            identity = true;
            nullable = false;
            return this;
        }

        /**
         * Marks the field as unique.
         *
         * @return this field builder
         */
        public FieldBuilder unique() {
            unique = true;
            return this;
        }

        /**
         * Sets how the field value is generated.
         *
         * @param value generation strategy
         * @return this field builder
         */
        public FieldBuilder generated(GeneratedValue value) {
            generated = value;
            return this;
        }

        /**
         * Sets the maximum length of this string field.
         *
         * @param length maximum string length
         * @return this field builder
         * @throws IllegalArgumentException if {@code length} is less than one
         * @deprecated Use {@link #length(int)} for a clearer method name.
         */
        @Deprecated(since = "1.3.0", forRemoval = false)
        public FieldBuilder field(@Range(from = 1, to = Integer.MAX_VALUE) int length) {
            return length(length);
        }

        /**
         * Sets this field to a string type with a maximum length.
         *
         * @param length maximum string length
         * @return this field builder
         * @throws IllegalArgumentException if {@code length} is less than one
         */
        public FieldBuilder length(@Range(from = 1, to = Integer.MAX_VALUE) int length) {
            type = FieldType.string(length);
            return this;
        }

        /**
         * Sets this field to a decimal type with the given precision and scale.
         *
         * @param precision maximum number of decimal digits
         * @param scale number of digits after the decimal point
         * @return this field builder
         * @throws IllegalArgumentException if the precision or scale is invalid
         */
        public FieldBuilder decimal(
                @Range(from = 1, to = Integer.MAX_VALUE) int precision,
                @Range(from = 0, to = Integer.MAX_VALUE) int scale) {
            type = FieldType.decimal(precision, scale);
            return this;
        }

        /**
         * Sets the column collation name (e.g. {@code "NOCASE"}).
         *
         * @param collation collation name
         * @return this field builder
         */
        public FieldBuilder collation(String collation) {
            settings.put(FieldDefinition.SETTING_COLLATION, Objects.requireNonNull(collation, "collation"));
            return this;
        }

        /**
         * Sets the column character set (e.g. {@code "utf8mb4"}).
         *
         * @param charset character set name
         * @return this field builder
         */
        public FieldBuilder charset(String charset) {
            settings.put(FieldDefinition.SETTING_CHARSET, Objects.requireNonNull(charset, "charset"));
            return this;
        }

        /**
         * Sets a SQL {@code DEFAULT} expression for the column.
         *
         * @param expression SQL default expression
         * @return this field builder
         */
        public FieldBuilder defaultValue(String expression) {
            settings.put(FieldDefinition.SETTING_DEFAULT, Objects.requireNonNull(expression, "expression"));
            return this;
        }

        /**
         * Adds a foreign-key constraint from this field to the target entity and field.
         *
         * @param targetEntity referenced entity name
         * @param targetField referenced field name
         * @return this field builder
         */
        public FieldBuilder references(String targetEntity, String targetField) {
            return references(targetEntity, targetField, ReferentialAction.NO_ACTION, ReferentialAction.NO_ACTION);
        }

        /**
         * Adds a foreign-key constraint from this field to the target entity and field with referential actions.
         *
         * @param targetEntity referenced entity name
         * @param targetField referenced field name
         * @param onDelete action when referenced record is deleted
         * @param onUpdate action when referenced record is updated
         * @return this field builder
         */
        public FieldBuilder references(
                String targetEntity, String targetField, ReferentialAction onDelete, ReferentialAction onUpdate) {
            entity.foreignKey(
                    entity.name + "_" + name + "_fk",
                    List.of(name),
                    targetEntity,
                    List.of(targetField),
                    onDelete,
                    onUpdate);
            return this;
        }

        /**
         * Adds a SQL {@code CHECK} constraint to the owning entity.
         *
         * @param expression SQL check expression
         * @return this field builder
         */
        public FieldBuilder check(String expression) {
            entity.check(expression);
            return this;
        }

        /**
         * Adds an adapter-specific field setting.
         *
         * @param key setting name
         * @param value setting value
         * @return this field builder
         */
        public FieldBuilder setting(String key, Object value) {
            settings.put(key, value);
            return this;
        }

        /**
         * Adds this field to the entity and returns its builder.
         *
         * @return parent entity builder
         * @throws IllegalArgumentException if the field name or type is invalid
         */
        public EntityBuilder add() {
            if (entity.fluentFields.remove(this)) entity.field(build());
            return entity;
        }

        private FieldDefinition build() {
            return new FieldDefinition(name, type, nullable, identity, unique, generated, settings);
        }
    }
}
