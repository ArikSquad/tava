package eu.mikart.tava.query;

import static org.junit.jupiter.api.Assertions.*;

import eu.mikart.tava.TavaException;
import eu.mikart.tava.data.MutationResult;
import eu.mikart.tava.data.Page;
import eu.mikart.tava.schema.annotation.Field;
import eu.mikart.tava.spi.KeysetCursor;
import eu.mikart.tava.spi.KeysetPagination;
import java.math.BigDecimal;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class QueryValidationTest {
    private static final Predicate.Operator IS_NULL = Predicate.Operator.IS_NULL;
    private static final Predicate.Operator IS_NOT_NULL = Predicate.Operator.IS_NOT_NULL;
    private static final Predicate.Operator IN = Predicate.Operator.IN;
    private static final Predicate.Operator CONTAINS = Predicate.Operator.CONTAINS;
    private static final Predicate.Operator STARTS_WITH = Predicate.Operator.STARTS_WITH;
    private static final Predicate.Operator EQ = Predicate.Operator.EQ;
    private static final Predicate.Operator NE = Predicate.Operator.NE;
    private static final Predicate.Operator LT = Predicate.Operator.LT;
    private static final Predicate.Operator GTE = Predicate.Operator.GTE;

    @Test
    void pageContinuationDependsOnCursorEvenForEmptyPages() {
        assertTrue(new Page<>(List.of(), "next").hasNext());
        assertFalse(new Page<>(List.of("last"), null).hasNext());
    }

    @Test
    void rejectsInvalidSorts() {
        assertThrows(IllegalArgumentException.class, () -> Sort.asc(" "));
        assertThrows(IllegalArgumentException.class, () -> new Sort("name", null));
    }

    @Test
    void rejectsEmptyPredicatesWithAmbiguousNativeSemantics() {
        assertThrows(IllegalArgumentException.class, () -> Predicate.in("id", List.of()));
        assertThrows(IllegalArgumentException.class, Predicate::and);
        assertThrows(IllegalArgumentException.class, Predicate::or);
    }

    @Test
    void predicateEdgeCases() {
        Predicate isNull = Predicate.isNull("field");
        assertEquals(IS_NULL, ((Predicate.Comparison) isNull).operator());
        assertNull(((Predicate.Comparison) isNull).value());

        Predicate isNotNull = Predicate.isNotNull("field");
        assertEquals(IS_NOT_NULL, ((Predicate.Comparison) isNotNull).operator());
        assertNull(((Predicate.Comparison) isNotNull).value());

        Predicate inSingle = Predicate.in("id", List.of("single"));
        assertEquals(IN, ((Predicate.Comparison) inSingle).operator());
        assertEquals(List.of("single"), ((Predicate.Comparison) inSingle).value());

        Predicate containsEmpty = Predicate.contains("field", "");
        assertEquals(CONTAINS, ((Predicate.Comparison) containsEmpty).operator());
        assertEquals("", ((Predicate.Comparison) containsEmpty).value());

        Predicate startsWithEmpty = Predicate.startsWith("field", "");
        assertEquals(STARTS_WITH, ((Predicate.Comparison) startsWithEmpty).operator());
        assertEquals("", ((Predicate.Comparison) startsWithEmpty).value());

        Predicate isNullWithInt = Predicate.isNull("intField");
        Predicate isNullWithString = Predicate.isNull("stringField");
        Predicate isNullWithBool = Predicate.isNull("boolField");
        assertNotNull(isNullWithInt);
        assertNotNull(isNullWithString);
        assertNotNull(isNullWithBool);

        Predicate inWithSet = Predicate.in("id", Set.of("a", "b"));
        assertEquals(2, ((List<?>) ((Predicate.Comparison) inWithSet).value()).size());
    }

    @Test
    void sortEdgeCases() {
        Sort sort1 = Sort.asc("field1");
        Sort sort2 = Sort.desc("field2");
        Sort sort3 = Sort.asc("field3");

        Query query = Query.builder().sort(sort1, sort2, sort3).build();
        assertEquals(3, query.sorting().size());
        assertEquals(Sort.Direction.ASC, query.sorting().get(0).direction());
        assertEquals(Sort.Direction.DESC, query.sorting().get(1).direction());
        assertEquals(Sort.Direction.ASC, query.sorting().get(2).direction());

        assertThrows(IllegalArgumentException.class, () -> new Sort(null, Sort.Direction.ASC));
        assertThrows(IllegalArgumentException.class, () -> new Sort("", Sort.Direction.ASC));
        assertThrows(IllegalArgumentException.class, () -> new Sort("  ", Sort.Direction.ASC));
    }

    @Test
    void queryBuilderEdgeCases() {
        Query queryLimitZero = Query.builder().limit(0).build();
        assertEquals(0, queryLimitZero.limit());

        Query queryWithCursorAndLimit =
                Query.builder().limit(10).cursor("cursor123").build();
        assertEquals(10, queryWithCursorAndLimit.limit());
        assertEquals("cursor123", queryWithCursorAndLimit.cursor());

        Query queryEmptyProjection = Query.builder().project().build();
        assertTrue(queryEmptyProjection.projection().isEmpty());

        Query queryNoProjection = Query.builder().build();
        assertTrue(queryNoProjection.projection().isEmpty());

        assertThrows(
                IllegalArgumentException.class, () -> Query.builder().limit(-1).build());

        Query allQuery = Query.all();
        assertEquals(Predicate.all(), allQuery.predicate());
        assertEquals(0, allQuery.limit());
        assertNull(allQuery.cursor());
    }

    @Test
    void keysetCursorRoundTripsNestedAndTypedValues() {
        Query query =
                Query.builder().where(Predicate.eq("active", true)).limit(8).build();
        List<Sort> order = List.of(Sort.asc("position"));
        Map<String, Object> nested = new LinkedHashMap<>();
        nested.put("values", List.of("text", 3, Collections.singletonList(null)));
        nested.put("flag", false);
        List<Object> position = List.of(List.of(
                "text",
                Sort.Direction.DESC,
                true,
                3,
                4L,
                new BigDecimal("1.250"),
                2.5d,
                UUID.fromString("17d9e58e-b821-4596-a92c-c5f50c41d2b2"),
                new byte[] {1, 2},
                Timestamp.from(Instant.parse("2026-11-09T12:00:00Z")),
                Date.valueOf("2026-11-09"),
                Instant.parse("2026-11-09T12:00:00Z"),
                OffsetDateTime.of(2026, 11, 9, 12, 0, 0, 0, ZoneOffset.UTC),
                LocalDate.parse("2026-11-09"),
                LocalDateTime.parse("2026-11-09T12:00:00"),
                nested,
                Collections.singletonList(null)));

        String token = KeysetCursor.encode("adapter:entity", query, order, position);
        List<Object> decoded = KeysetCursor.decode(token, "adapter:entity", query, order);

        assertEquals(1, decoded.size());
        List<?> values = (List<?>) decoded.getFirst();
        assertEquals("text", values.get(0));
        assertEquals("DESC", values.get(1));
        assertEquals(true, values.get(2));
        assertEquals(3, values.get(3));
        assertEquals(4L, values.get(4));
        assertEquals(new BigDecimal("1.250"), values.get(5));
        assertEquals(2.5d, values.get(6));
        assertEquals(UUID.fromString("17d9e58e-b821-4596-a92c-c5f50c41d2b2"), values.get(7));
        assertArrayEquals(new byte[] {1, 2}, (byte[]) values.get(8));
        assertEquals(Timestamp.from(Instant.parse("2026-11-09T12:00:00Z")), values.get(9));
        assertEquals(LocalDate.parse("2026-11-09"), values.get(10));
        assertEquals(Instant.parse("2026-11-09T12:00:00Z"), values.get(11));
        assertEquals(OffsetDateTime.of(2026, 11, 9, 12, 0, 0, 0, ZoneOffset.UTC), values.get(12));
        assertEquals(LocalDate.parse("2026-11-09"), values.get(13));
        assertEquals(LocalDateTime.parse("2026-11-09T12:00:00"), values.get(14));
        assertEquals(nested, values.get(15));
        assertEquals(Collections.singletonList(null), values.get(16));
    }

    @Test
    void keysetCursorRejectsMismatchedAndUnsupportedValues() {
        Query query = Query.all();
        List<Sort> order = List.of(Sort.asc("id"));
        String token = KeysetCursor.encode("adapter:entity", query, order, Collections.singletonList(null));

        assertNull(KeysetCursor.decode(token, "adapter:entity", query, order).getFirst());
        assertThrows(IllegalArgumentException.class, () -> KeysetCursor.decode(token, "other:entity", query, order));
        assertThrows(
                IllegalArgumentException.class, () -> KeysetCursor.decode("invalid", "adapter:entity", query, order));
        assertThrows(
                IllegalArgumentException.class, () -> KeysetCursor.encode("adapter:entity", query, order, List.of()));
        assertThrows(
                TavaException.Capability.class,
                () -> KeysetCursor.encode("adapter:entity", query, order, List.of(new Object())));
    }

    @Test
    void mutationEdgeCases() {
        Mutation mutation = Mutation.builder().set("field", null).build();
        assertNull(mutation.values().get("field"));

        Mutation increment = Mutation.builder()
                .increment(new FieldRef<>("count", Integer.class), 5)
                .build();
        assertEquals(1, increment.operations().size());
        assertEquals(
                Mutation.Kind.INCREMENT, increment.operations().get("count").kind());
        assertEquals(5, increment.operations().get("count").value());

        assertThrows(
                NullPointerException.class,
                () -> Mutation.builder().increment(new FieldRef<>("count", Integer.class), null));

        FieldRef<Record, Collection<String>> tags = FieldRef.collection("tags", String.class);
        Mutation appendIfAbsent =
                Mutation.builder().appendIfAbsent(tags, "newTag").build();
        assertEquals(
                Mutation.Kind.APPEND_IF_ABSENT,
                appendIfAbsent.operations().get("tags").kind());
        assertEquals("newTag", appendIfAbsent.operations().get("tags").value());

        Mutation remove = Mutation.builder().remove(tags, "oldTag").build();
        assertEquals(Mutation.Kind.REMOVE, remove.operations().get("tags").kind());
        assertEquals("oldTag", remove.operations().get("tags").value());

        Mutation clear = Mutation.builder().set("tags", List.of()).build();
        assertEquals(List.of(), clear.values().get("tags"));
    }

    @Test
    void junctionPredicatesEdgeCases() {
        Predicate singleAnd = Predicate.and(Predicate.eq("a", 1));
        assertTrue(singleAnd instanceof Predicate.Junction);
        assertTrue(((Predicate.Junction) singleAnd).and());
        assertEquals(1, ((Predicate.Junction) singleAnd).predicates().size());

        Predicate singleOr = Predicate.or(Predicate.eq("b", 2));
        assertTrue(singleOr instanceof Predicate.Junction);
        assertFalse(((Predicate.Junction) singleOr).and());
        assertEquals(1, ((Predicate.Junction) singleOr).predicates().size());

        Predicate nestedAnd = Predicate.and(
                Predicate.and(Predicate.eq("x", 1), Predicate.eq("y", 2)),
                Predicate.or(Predicate.eq("z", 3), Predicate.eq("w", 4)));
        assertTrue(nestedAnd instanceof Predicate.Junction);
        List<Predicate> topPredicates = ((Predicate.Junction) nestedAnd).predicates();
        assertEquals(2, topPredicates.size());
        assertTrue(topPredicates.get(0) instanceof Predicate.Junction);
        assertTrue(((Predicate.Junction) topPredicates.get(0)).and());
        assertTrue(topPredicates.get(1) instanceof Predicate.Junction);
        assertFalse(((Predicate.Junction) topPredicates.get(1)).and());

        Predicate deepNesting = Predicate.and(
                Predicate.or(Predicate.and(Predicate.eq("a", 1)), Predicate.or(Predicate.eq("b", 2))),
                Predicate.and(Predicate.or(Predicate.eq("c", 3)), Predicate.and(Predicate.eq("d", 4))));
        assertTrue(deepNesting instanceof Predicate.Junction);
    }

    @Test
    void comparisonOperatorsWithNullValues() {
        Predicate eqNull = Predicate.eq("field", null);
        assertEquals(EQ, ((Predicate.Comparison) eqNull).operator());
        assertNull(((Predicate.Comparison) eqNull).value());

        Predicate neNull = Predicate.ne("field", null);
        assertEquals(NE, ((Predicate.Comparison) neNull).operator());
        assertNull(((Predicate.Comparison) neNull).value());

        Predicate ltNull = Predicate.lt("field", null);
        assertEquals(LT, ((Predicate.Comparison) ltNull).operator());
        assertNull(((Predicate.Comparison) ltNull).value());

        Predicate gteNull = Predicate.gte("field", null);
        assertEquals(GTE, ((Predicate.Comparison) gteNull).operator());
        assertNull(((Predicate.Comparison) gteNull).value());
    }

    @Test
    void fieldRefInPredicates() {
        FieldRef<Record, String> stringRef = new FieldRef<>("name", String.class);
        FieldRef<Record, Integer> intRef = new FieldRef<>("age", Integer.class);

        Predicate eqString = Predicate.eq(stringRef, "test");
        assertEquals("name", ((Predicate.Comparison) eqString).field());
        assertEquals("test", ((Predicate.Comparison) eqString).value());

        Predicate eqInt = Predicate.eq(intRef, 42);
        assertEquals("age", ((Predicate.Comparison) eqInt).field());
        assertEquals(42, ((Predicate.Comparison) eqInt).value());

        Predicate inWithFieldRef = Predicate.in("ids", List.of(1, 2, 3));
        assertEquals("ids", ((Predicate.Comparison) inWithFieldRef).field());
    }

    @Test
    void typedFieldsBuildPortableExpressions() {
        var score = FieldRef.of("score", Integer.class);
        var name = FieldRef.of("name", String.class);
        var tags = FieldRef.collection("tags", String.class);
        assertEquals(Predicate.ne("score", 3), score.ne(3).predicate());
        assertEquals(Predicate.lt("score", 3), score.lt(3).predicate());
        assertEquals(Predicate.lte("score", 3), Predicate.lte(score, 3));
        assertEquals(Predicate.gt("score", 3), Predicate.gt(score, 3));
        assertEquals(Predicate.gte("score", 3), score.gte(3).predicate());
        assertEquals(
                Predicate.in("score", List.of(1, 3)), score.in(List.of(1, 3)).predicate());
        assertEquals(Predicate.isNull("score"), score.isNull().predicate());
        assertEquals(Predicate.isNotNull("score"), score.isNotNull().predicate());
        assertEquals(Predicate.startsWith("name", "A"), Predicate.startsWith(name, "A"));
        assertEquals(Predicate.contains("name", "A"), Predicate.contains(name, "A"));
        assertEquals(Predicate.contains("tags", "A"), Predicate.contains(tags, "A"));
        Query query = Query.builder()
                .project(score, name)
                .sort(score.desc().sort(), name.asc().sort())
                .build();
        assertEquals(List.of("score", "name"), query.projection());
        assertEquals(List.of(Sort.desc("score"), Sort.asc("name")), query.sorting());

        assertEquals(Predicate.startsWith("name", "A"), name.startsWith("A").predicate());
        assertEquals(Predicate.contains("name", "A"), name.contains("A").predicate());
        assertEquals(
                Predicate.eqIgnoreCase("name", "ada"), name.eqIgnoreCase("ada").predicate());
        assertEquals(
                Predicate.startsWithIgnoreCase("name", "a"),
                name.startsWithIgnoreCase("a").predicate());
        assertEquals(
                Predicate.containsIgnoreCase("name", "d"),
                name.containsIgnoreCase("d").predicate());
        assertEquals(Predicate.not(Predicate.eq("score", 3)), score.eq(3).not().predicate());
        assertEquals(Predicate.all(), TypedQuery.Filter.<MappedFields>all().predicate());

        FieldRef<MappedFields, String> typedName = FieldRef.of(MappedFields.class, "name", String.class);
        assertEquals(Predicate.eq("display_name", "Ada"), Predicate.eq(typedName, "Ada"));
        assertEquals(Predicate.eqIgnoreCase("display_name", "ada"), Predicate.eqIgnoreCase(typedName, "ada"));
        assertEquals(
                Predicate.startsWithIgnoreCase("display_name", "a"), Predicate.startsWithIgnoreCase(typedName, "a"));
        assertEquals(Predicate.containsIgnoreCase("display_name", "d"), Predicate.containsIgnoreCase(typedName, "d"));
        assertEquals(
                "Z",
                Mutation.builder()
                        .max(typedName, "Z")
                        .build()
                        .operations()
                        .get("display_name")
                        .value());
        assertEquals(
                "A",
                Mutation.builder()
                        .min(typedName, "A")
                        .build()
                        .operations()
                        .get("display_name")
                        .value());
        assertEquals(
                "fallback",
                Mutation.builder()
                        .setIfNull(typedName, "fallback")
                        .build()
                        .operations()
                        .get("display_name")
                        .value());

        Query offsetQuery = Query.builder().limit(10).offset(20).build();
        assertEquals(20, offsetQuery.offset());
        assertEquals(30, offsetQuery.withOffset(30).offset());
        assertThrows(
                IllegalArgumentException.class, () -> Query.builder().offset(-1).build());
        assertThrows(
                IllegalArgumentException.class,
                () -> Query.builder().offset(5).cursor("abc").build());

        var typedQuery =
                TypedQuery.builder(MappedFields.class).limit(5).offset(10).build();
        assertEquals(10, typedQuery.untyped().offset());
        assertEquals(15, typedQuery.withOffset(15).untyped().offset());

        var typedAgg = TypedAggregation.builder(MappedFields.class)
                .where(TypedQuery.Filter.all())
                .groupBy(typedName)
                .count("total")
                .countWhere(
                        "high",
                        FieldRef.of(MappedFields.class, "score", Integer.class).gte(10))
                .sum("sumScore", FieldRef.of(MappedFields.class, "score", Integer.class))
                .sumWhere(
                        "highSum",
                        FieldRef.of(MappedFields.class, "score", Integer.class),
                        FieldRef.of(MappedFields.class, "score", Integer.class).gte(10))
                .avg("avgScore", FieldRef.of(MappedFields.class, "score", Integer.class))
                .min("minScore", FieldRef.of(MappedFields.class, "score", Integer.class))
                .max("maxScore", FieldRef.of(MappedFields.class, "score", Integer.class))
                .build();
        assertEquals(7, typedAgg.untyped().metrics().size());
        assertNotNull(typedAgg.untyped().metrics().get(1).filter());

        assertTrue(MutationResult.changed(1, MutationResult.Outcome.DELETED).deleted());
        assertTrue(new MutationResult(1, 0, 0, MutationResult.Outcome.UNCHANGED).unchanged());

        Predicate afterNonNull = KeysetPagination.after(
                List.of(Sort.desc("score"), Sort.asc("id")), List.of(10, "a"), Set.of("score", "id"));
        assertEquals(
                Predicate.or(
                        Predicate.and(Predicate.lt("score", 10)),
                        Predicate.and(Predicate.eq("score", 10), Predicate.gt("id", "a"))),
                afterNonNull);

        Query notQuery = Query.builder()
                .where(Predicate.not(Predicate.eq("active", false)))
                .build();
        String notToken = KeysetCursor.encode("adapter:entity", notQuery, List.of(Sort.asc("id")), List.of("a"));
        assertEquals(List.of("a"), KeysetCursor.decode(notToken, "adapter:entity", notQuery, List.of(Sort.asc("id"))));
    }

    record MappedFields(@Field("display_name") String name, int score) {}

    @Test
    void recordFieldsResolveMappedNamesAndRejectWrongTypes() {
        assertEquals(FieldRef.of("display_name", String.class), FieldRef.of(MappedFields.class, "name", String.class));
        assertEquals(FieldRef.of("score", Integer.class), FieldRef.of(MappedFields.class, "score", Integer.class));
        assertThrows(IllegalArgumentException.class, () -> FieldRef.of(MappedFields.class, "missing", String.class));
        assertThrows(IllegalArgumentException.class, () -> FieldRef.of(MappedFields.class, "score", String.class));
    }

    @Test
    void boundPagesRetainQueryAndIncludeEmptyPages() {
        Query initial = Query.builder()
                .where(Predicate.eq("active", true))
                .project("id")
                .sort(Sort.asc("id"))
                .limit(7)
                .cursor("start")
                .build();
        var requests = new ArrayList<Query>();
        var pages = Pages.<Integer>cursor(initial, query -> {
            requests.add(query);
            return requests.size() == 1 ? new Page<>(List.of(), "second") : new Page<>(List.of(42), null);
        });
        assertTrue(requests.isEmpty());
        assertTrue(pages.hasNext());
        assertTrue(requests.isEmpty());
        assertEquals(List.of(), pages.next().items());
        assertEquals(List.of(42), pages.next().items());
        assertFalse(pages.hasNext());
        assertThrows(NoSuchElementException.class, pages::next);
        assertEquals(List.of(initial, initial.withCursor("second")), requests);
        assertEquals("start", initial.cursor());
    }

    @Test
    void pageAndItemTraversalRejectRepeatedCursors() {
        var cursor = Pages.<Integer>cursor(Query.all(), query -> new Page<>(List.of(), "repeat"));
        cursor.next();
        assertThrows(IllegalStateException.class, cursor::next);
        assertFalse(cursor.hasNext());
        try (var stream = Pages.<Integer>stream(Query.all(), query -> new Page<>(List.of(), "repeat"))) {
            assertThrows(IllegalStateException.class, stream::count);
        }
        try (var stream = Pages.<Integer>stream(
                Query.all(),
                query -> query.cursor() == null ? new Page<>(List.of(), "next") : new Page<>(List.of(42), null))) {
            assertEquals(List.of(42), stream.toList());
        }
    }
}
