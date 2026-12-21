package eu.mikart.tava.schema;

import eu.mikart.tava.query.Sort;
import eu.mikart.tava.schema.annotation.*;
import java.lang.annotation.Annotation;
import java.lang.reflect.RecordComponent;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/** Derives entity schema definitions from Java record components and their annotations. */
public final class RecordSchemas {
    private static final ClassValue<EntityDefinition> CACHE = new ClassValue<>() {
        @Override
        protected EntityDefinition computeValue(final Class<?> type) {
            return describeUncached(type);
        }
    };

    /** Creates a record schema introspector. */
    public RecordSchemas() {}

    /**
     * Describes a record type as an entity schema.
     *
     * @param type record type to inspect
     * @return entity definition derived from the record and its schema annotations
     * @throws IllegalArgumentException if the type is not a record or has an unsupported field type
     * @throws NullPointerException if {@code type} is {@code null}
     */
    public static @NotNull EntityDefinition describe(final @NotNull Class<? extends Record> type) {
        if (!type.isRecord()) throw new IllegalArgumentException(type.getName() + " is not a record");
        return CACHE.get(type);
    }

    private static @NotNull EntityDefinition describeUncached(final @NotNull Class<?> rawType) {
        @SuppressWarnings("unchecked")
        final Class<? extends Record> type = (Class<? extends Record>) rawType;
        final Entity entity = type.getAnnotation(Entity.class);
        final String name =
                entity != null && !entity.value().isBlank() ? entity.value() : decapitalize(type.getSimpleName());
        final RecordComponent[] components = type.getRecordComponents();
        final List<FieldDefinition> fields = new ArrayList<>(components.length);
        final Map<String, String> componentToField = new LinkedHashMap<>(components.length);
        for (final RecordComponent component : components) {
            FieldDefinition described = describe(component);
            fields.add(described);
            componentToField.put(component.getName(), described.name());
        }
        final List<IndexDefinition> indexes = new ArrayList<>();
        for (final Index index : type.getAnnotationsByType(Index.class)) {
            indexes.add(describeIndex(name, null, index, componentToField));
        }
        for (final RecordComponent component : components) {
            String fieldName = componentToField.get(component.getName());
            for (final Index index : component.getAnnotationsByType(Index.class)) {
                indexes.add(describeIndex(name, fieldName, index, componentToField));
            }
        }
        final List<Map<String, Object>> foreignKeys = new ArrayList<>();
        for (final ForeignKey fk : type.getAnnotationsByType(ForeignKey.class)) {
            foreignKeys.add(describeForeignKey(name, null, fk, componentToField).toSettings());
        }
        for (final RecordComponent component : components) {
            String fieldName = componentToField.get(component.getName());
            for (final ForeignKey fk : component.getAnnotationsByType(ForeignKey.class)) {
                foreignKeys.add(describeForeignKey(name, fieldName, fk, componentToField)
                        .toSettings());
            }
        }
        final List<Map<String, Object>> checks = new ArrayList<>();
        for (final Check check : type.getAnnotationsByType(Check.class)) {
            checks.add(new CheckDefinition(check.name(), check.value()).toSettings());
        }
        for (final RecordComponent component : components) {
            for (final Check check : component.getAnnotationsByType(Check.class)) {
                checks.add(new CheckDefinition(check.name(), check.value()).toSettings());
            }
        }
        final Map<String, Object> entitySettings =
                new LinkedHashMap<>(settings(type.getAnnotationsByType(AdapterSetting.class)));
        final TableOptions tableOptions = type.getAnnotation(TableOptions.class);
        if (tableOptions != null && !tableOptions.value().isBlank()) {
            entitySettings.put(EntityDefinition.SETTING_TABLE_OPTIONS, tableOptions.value());
        }
        if (!foreignKeys.isEmpty()) entitySettings.put(EntityDefinition.SETTING_FOREIGN_KEYS, List.copyOf(foreignKeys));
        if (!checks.isEmpty()) entitySettings.put(EntityDefinition.SETTING_CHECKS, List.copyOf(checks));
        for (final FieldDefinition field : fields) {
            if ("true".equals(field.settings().get("dynamodb.partitionKey"))) {
                if (entitySettings.put("dynamodb.partitionKey", field.name()) != null)
                    throw new IllegalArgumentException("Only one DynamoDB partition key is supported");
            }
        }
        return new EntityDefinition(name, fields, indexes, entitySettings);
    }

    private static IndexDefinition describeIndex(
            String entityName,
            @Nullable String componentField,
            Index annotation,
            Map<String, String> componentToField) {
        String[] rawFields = annotation.fields();
        List<String> resolvedFields;
        if (rawFields.length == 0) {
            if (componentField == null) throw new IllegalArgumentException("@Index requires fields()");
            resolvedFields = List.of(componentField);
        } else {
            resolvedFields = new ArrayList<>(rawFields.length);
            for (String raw : rawFields) {
                resolvedFields.add(componentToField.getOrDefault(raw, raw));
            }
        }
        Sort.Direction[] directions = annotation.directions();
        if (directions.length > resolvedFields.size()) {
            throw new IllegalArgumentException("@Index directions() cannot exceed fields() count");
        }
        String[] collations = annotation.collations();
        if (collations.length > resolvedFields.size()) {
            throw new IllegalArgumentException("@Index collations() cannot exceed fields() count");
        }
        String[] expressions = annotation.expressions();
        if (expressions.length > resolvedFields.size()) {
            throw new IllegalArgumentException("@Index expressions() cannot exceed fields() count");
        }
        Map<String, Object> indexSettings = new LinkedHashMap<>();
        for (int i = 0; i < directions.length; i++) {
            if (directions[i] == Sort.Direction.DESC) {
                indexSettings.put(IndexDefinition.DIRECTION_PREFIX + resolvedFields.get(i), Sort.Direction.DESC.name());
            }
        }
        for (int i = 0; i < collations.length; i++) {
            if (collations[i] != null && !collations[i].isBlank()) {
                indexSettings.put(IndexDefinition.COLLATION_PREFIX + resolvedFields.get(i), collations[i]);
            }
        }
        for (int i = 0; i < expressions.length; i++) {
            if (expressions[i] != null && !expressions[i].isBlank()) {
                indexSettings.put(IndexDefinition.EXPRESSION_PREFIX + resolvedFields.get(i), expressions[i]);
            }
        }
        String indexName = annotation.name().isBlank()
                ? entityName + "_" + String.join("_", resolvedFields) + (annotation.unique() ? "_unique" : "_idx")
                : annotation.name();
        return new IndexDefinition(indexName, resolvedFields, annotation.unique(), indexSettings);
    }

    private static ForeignKeyDefinition describeForeignKey(
            String entityName,
            @Nullable String componentField,
            ForeignKey annotation,
            Map<String, String> componentToField) {
        String[] rawFields = annotation.fields();
        List<String> resolvedFields;
        if (rawFields.length == 0) {
            if (componentField == null) throw new IllegalArgumentException("@ForeignKey requires fields()");
            resolvedFields = List.of(componentField);
        } else {
            resolvedFields = new ArrayList<>(rawFields.length);
            for (String raw : rawFields) {
                resolvedFields.add(componentToField.getOrDefault(raw, raw));
            }
        }
        String targetEntity;
        List<String> targetFields;
        Class<? extends Record> targetClass = annotation.target();
        if (targetClass != Record.class) {
            EntityDefinition targetDef = describe(targetClass);
            if (!annotation.entity().isBlank() && !annotation.entity().equals(targetDef.name())) {
                throw new IllegalArgumentException("@ForeignKey entity() and target() disagree");
            }
            targetEntity = targetDef.name();
            if (annotation.targetFields().length > 0) {
                targetFields = List.of(annotation.targetFields());
            } else {
                List<String> identities = targetDef.fields().stream()
                        .filter(FieldDefinition::identity)
                        .map(FieldDefinition::name)
                        .toList();
                targetFields = identities.isEmpty() ? resolvedFields : identities;
            }
        } else {
            if (annotation.entity().isBlank())
                throw new IllegalArgumentException("@ForeignKey requires entity() or target()");
            targetEntity = annotation.entity();
            targetFields = annotation.targetFields().length > 0 ? List.of(annotation.targetFields()) : resolvedFields;
        }
        String fkName = annotation.name().isBlank()
                ? entityName + "_" + String.join("_", resolvedFields) + "_fk"
                : annotation.name();
        return new ForeignKeyDefinition(
                fkName, resolvedFields, targetEntity, targetFields, annotation.onDelete(), annotation.onUpdate());
    }

    private static @NotNull FieldDefinition describe(final @NotNull RecordComponent component) {
        final Field field = component.getAnnotation(Field.class);
        final String name = field != null && !field.value().isBlank() ? field.value() : component.getName();
        final boolean identity = component.isAnnotationPresent(Identity.class);
        final boolean nullable =
                !component.getType().isPrimitive() && !identity && !component.isAnnotationPresent(Required.class);
        final Generated generated = component.getAnnotation(Generated.class);
        return new FieldDefinition(
                name,
                typeOf(component.getType(), field),
                nullable,
                identity,
                component.isAnnotationPresent(Unique.class),
                generated == null ? GeneratedValue.NONE : generated.value(),
                settings(component));
    }

    private static @NotNull FieldType typeOf(final @NotNull Class<?> type, final @Nullable Field field) {
        if (type == String.class)
            return field != null && field.length() > 0
                    ? FieldType.string(field.length())
                    : FieldType.of(LogicalType.TEXT);
        if (type.isEnum()) return FieldType.of(LogicalType.STRING);
        if (type == int.class || type == Integer.class || type == short.class || type == Short.class)
            return FieldType.of(LogicalType.INT32);
        if (type == long.class || type == Long.class) return FieldType.of(LogicalType.INT64);
        if (type == double.class || type == Double.class) return FieldType.of(LogicalType.FLOAT64);
        if (type == boolean.class || type == Boolean.class) return FieldType.of(LogicalType.BOOLEAN);
        if (type == UUID.class) return FieldType.of(LogicalType.UUID);
        if (type == Instant.class || type == OffsetDateTime.class) return FieldType.of(LogicalType.INSTANT);
        if (type == LocalDate.class) return FieldType.of(LogicalType.LOCAL_DATE);
        if (type == LocalDateTime.class) return FieldType.of(LogicalType.LOCAL_DATE_TIME);
        if (type == byte[].class) return FieldType.of(LogicalType.BINARY);
        if (type == BigDecimal.class) {
            if (field == null || field.precision() < 1) {
                throw new IllegalArgumentException("BigDecimal field requires @Field(precision=..., scale=...)");
            }
            return FieldType.decimal(field.precision(), Math.max(field.scale(), 0));
        }
        if (Map.class.isAssignableFrom(type) || Collection.class.isAssignableFrom(type) || type.isRecord())
            return FieldType.of(LogicalType.JSON);
        throw new IllegalArgumentException("Unsupported record field type " + type.getTypeName());
    }

    private static @NotNull Map<String, Object> settings(final @NotNull AdapterSetting[] annotations) {
        final Map<String, Object> settings = new LinkedHashMap<>();
        for (final AdapterSetting setting : annotations) {
            settings.put(setting.adapter() + "." + setting.key(), setting.value());
        }
        return settings;
    }

    private static @NotNull Map<String, Object> settings(final @NotNull RecordComponent component) {
        final Map<String, Object> settings =
                new LinkedHashMap<>(settings(component.getAnnotationsByType(AdapterSetting.class)));
        final Collation collation = component.getAnnotation(Collation.class);
        if (collation != null && !collation.value().isBlank()) {
            settings.put(FieldDefinition.SETTING_COLLATION, collation.value());
        }
        final Charset charset = component.getAnnotation(Charset.class);
        if (charset != null && !charset.value().isBlank()) {
            settings.put(FieldDefinition.SETTING_CHARSET, charset.value());
        }
        final Default defaultValue = component.getAnnotation(Default.class);
        if (defaultValue != null && !defaultValue.value().isBlank()) {
            settings.put(FieldDefinition.SETTING_DEFAULT, defaultValue.value());
        }
        for (final Annotation annotation : component.getAnnotations()) {
            final AdapterOverride override = annotation.annotationType().getAnnotation(AdapterOverride.class);
            if (override == null) continue;
            try {
                // Adapter-specific annotations keep the public model clean while still carrying vendor hints.
                final Object value =
                        annotation.annotationType().getMethod("value").invoke(annotation);
                settings.put(override.adapter() + "." + override.key(), value);
            } catch (ReflectiveOperationException failure) {
                throw new IllegalArgumentException("Adapter override annotation must expose value()", failure);
            }
        }
        return settings;
    }

    private static @NotNull String decapitalize(final @NotNull String value) {
        return Character.toLowerCase(value.charAt(0)) + value.substring(1);
    }
}
