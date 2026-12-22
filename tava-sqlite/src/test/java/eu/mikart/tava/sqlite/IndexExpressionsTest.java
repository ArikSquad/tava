package eu.mikart.tava.sqlite;

import static org.junit.jupiter.api.Assertions.*;

import eu.mikart.tava.jdbc.IndexExpressions;
import eu.mikart.tava.query.Sort;
import java.util.List;
import org.junit.jupiter.api.Test;

class IndexExpressionsTest {
    @Test
    void normalizesHarmlessFormattingDifferences() {
        String expected = IndexExpressions.normalize("LOWER(player_name)");
        assertEquals(expected, IndexExpressions.normalize("(LOWER(player_name))"));
        assertEquals(expected, IndexExpressions.normalize("((lower(`player_name`)))"));
        assertEquals(expected, IndexExpressions.normalize("lower( \"player_name\" )"));
        assertEquals(expected, IndexExpressions.normalize("LOWER((player_name))"));
        assertEquals(expected, IndexExpressions.normalize("LOWER([PLAYER_NAME])"));
    }

    @Test
    void preservesStringLiteralContentsAndStripsCharsetIntroducer() {
        assertEquals(
                IndexExpressions.normalize("COALESCE(name, 'Unknown')"),
                IndexExpressions.normalize("coalesce(`name`, _utf8mb4'Unknown')"));
        assertNotEquals(
                IndexExpressions.normalize("COALESCE(name, 'Unknown')"),
                IndexExpressions.normalize("COALESCE(name, 'unknown')"));
        assertNotEquals(
                IndexExpressions.normalize("COALESCE(name, 'a b')"),
                IndexExpressions.normalize("COALESCE(name, 'a  b')"));
    }

    @Test
    void preservesMeaningfulGroupingAndOperators() {
        assertNotEquals(IndexExpressions.normalize("(a + b) * c"), IndexExpressions.normalize("a + (b * c)"));
        assertNotEquals(
                IndexExpressions.normalize("LOWER(player_name)"), IndexExpressions.normalize("UPPER(player_name)"));
        assertNotEquals(
                IndexExpressions.normalize("LOWER(player_name)"), IndexExpressions.normalize("LOWER(other_name)"));
    }

    @Test
    void parsesSqliteCreateIndexKeys() {
        String sql = "CREATE INDEX \"idx_lookup\" ON \"punishments\" "
                + "((LOWER(player_name)) COLLATE NOCASE DESC, \"type\", date_removed ASC, date_start DESC)";
        List<IndexExpressions.ParsedKey> keys = IndexExpressions.parseCreateIndexKeys(sql);
        assertNotNull(keys);
        assertEquals(4, keys.size());
        assertEquals("(LOWER(player_name))", keys.get(0).expression());
        assertEquals("NOCASE", keys.get(0).collation());
        assertEquals(Sort.Direction.DESC, keys.get(0).direction());
        assertEquals("\"type\"", keys.get(1).expression());
        assertNull(keys.get(1).collation());
        assertEquals(Sort.Direction.ASC, keys.get(1).direction());
        assertEquals("date_removed", keys.get(2).expression());
        assertEquals(Sort.Direction.ASC, keys.get(2).direction());
        assertEquals("date_start", keys.get(3).expression());
        assertEquals(Sort.Direction.DESC, keys.get(3).direction());
    }

    @Test
    void parsesKeysWithNestedCommasAndComments() {
        String sql = "CREATE INDEX idx_nested ON items ("
                + "/* comment */ COALESCE(a, 'x, y'), "
                + "b DESC -- trailing comment\n"
                + ")";
        List<IndexExpressions.ParsedKey> keys = IndexExpressions.parseCreateIndexKeys(sql);
        assertNotNull(keys);
        assertEquals(2, keys.size());
        assertEquals("COALESCE(a, 'x, y')", keys.get(0).expression());
        assertEquals("b", keys.get(1).expression());
        assertEquals(Sort.Direction.DESC, keys.get(1).direction());
    }

    @Test
    void returnsNullForUnparseableSql() {
        assertNull(IndexExpressions.parseCreateIndexKeys(null));
        assertNull(IndexExpressions.parseCreateIndexKeys(""));
        assertNull(IndexExpressions.parseCreateIndexKeys("NOT VALID SQL"));
    }
}
