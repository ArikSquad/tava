package eu.mikart.tava.jdbc;

import eu.mikart.tava.query.Sort;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/** Internal helpers for normalizing SQL index expressions and parsing {@code CREATE INDEX} key definitions. */
public final class IndexExpressions {
    /** Index-level setting key listing parts of an inspected index that could not be verified. */
    public static final String UNVERIFIED_INDEX_KEY = "inspection.unverified";

    /** Per-field setting key prefix listing parts of an inspected index key that could not be verified. */
    public static final String UNVERIFIED_PREFIX = "inspection.unverified.";

    /**
     * Parsed key entry extracted from a {@code CREATE INDEX} SQL statement.
     *
     * @param expression raw key expression SQL text
     * @param collation explicit key collation name, or {@code null} if unspecified
     * @param direction sort direction for the key
     */
    public record ParsedKey(
            @NotNull String expression,
            @Nullable String collation,
            @NotNull Sort.Direction direction) {}

    private static final Pattern CHARSET_INTRODUCER = Pattern.compile("^_[a-zA-Z0-9]+$");

    private static final Set<String> KEYWORDS = Set.of(
            "and",
            "or",
            "not",
            "is",
            "null",
            "true",
            "false",
            "in",
            "like",
            "glob",
            "match",
            "regexp",
            "between",
            "case",
            "when",
            "then",
            "else",
            "end",
            "cast",
            "as",
            "collate",
            "escape",
            "asc",
            "desc",
            "distinct");

    private enum TokenKind {
        IDENT,
        STRING,
        NUMBER,
        LPAREN,
        RPAREN,
        COMMA,
        DOT,
        OP
    }

    private record Token(TokenKind kind, String text, int start, int end) {}

    private IndexExpressions() {}

    /**
     * Normalizes a SQL index expression so harmless dialect formatting differences compare equal.
     *
     * <p>Normalizes identifier quoting, unquoted keyword/function/identifier case, whitespace outside string literals,
     * MySQL charset introducers on string literals, and redundant parentheses while preserving string literal contents
     * and non-redundant grouping.
     *
     * @param expression raw SQL expression
     * @return canonical normalized representation
     */
    public static @NotNull String normalize(final @NotNull String expression) {
        List<Token> tokens = tokenize(expression, true);
        if (tokens.isEmpty()) return "";
        List<Token> simplified = stripRedundantParens(tokens);
        StringBuilder out = new StringBuilder();
        Token prev = null;
        for (Token token : simplified) {
            if (prev != null && needsSpace(prev, token)) {
                out.append(' ');
            }
            out.append(token.text());
            prev = token;
        }
        return out.toString();
    }

    /**
     * Parses the ordered index key list from a SQLite (or ANSI-style) {@code CREATE [UNIQUE] INDEX ... ON table (...)}
     * statement.
     *
     * @param createIndexSql raw {@code CREATE INDEX} SQL statement
     * @return parsed keys in declaration order, or {@code null} if the statement cannot be parsed reliably
     */
    public static @Nullable List<ParsedKey> parseCreateIndexKeys(final @Nullable String createIndexSql) {
        if (createIndexSql == null || createIndexSql.isBlank()) return null;
        List<Token> tokens = tokenize(createIndexSql, false);
        int onIndex = -1;
        int depth = 0;
        for (int i = 0; i < tokens.size(); i++) {
            Token token = tokens.get(i);
            if (token.kind() == TokenKind.LPAREN) {
                depth++;
            } else if (token.kind() == TokenKind.RPAREN) {
                depth--;
                if (depth < 0) return null;
            } else if (depth == 0
                    && token.kind() == TokenKind.IDENT
                    && token.text().equalsIgnoreCase("ON")) {
                onIndex = i;
                break;
            }
        }
        if (onIndex < 0) return null;
        int openParen = -1;
        for (int i = onIndex + 1; i < tokens.size(); i++) {
            Token token = tokens.get(i);
            if (token.kind() == TokenKind.LPAREN) {
                openParen = i;
                break;
            }
        }
        if (openParen < 0) return null;
        int closeParen = findMatchingParen(tokens, openParen);
        if (closeParen < 0) return null;

        int listStart = tokens.get(openParen).end();
        int listEnd = tokens.get(closeParen).start();
        if (listStart > listEnd) return null;

        List<int[]> slices = new ArrayList<>();
        int sliceStart = listStart;
        depth = 0;
        for (int i = openParen + 1; i < closeParen; i++) {
            Token token = tokens.get(i);
            if (token.kind() == TokenKind.LPAREN) {
                depth++;
            } else if (token.kind() == TokenKind.RPAREN) {
                depth--;
                if (depth < 0) return null;
            } else if (depth == 0 && token.kind() == TokenKind.COMMA) {
                slices.add(new int[] {sliceStart, token.start()});
                sliceStart = token.end();
            }
        }
        slices.add(new int[] {sliceStart, listEnd});

        List<ParsedKey> keys = new ArrayList<>(slices.size());
        for (int[] slice : slices) {
            String rawPart = createIndexSql.substring(slice[0], slice[1]).trim();
            if (rawPart.isEmpty()) return null;
            ParsedKey key = parseSingleKey(rawPart);
            if (key == null) return null;
            keys.add(key);
        }
        return keys.isEmpty() ? null : List.copyOf(keys);
    }

    private static @Nullable ParsedKey parseSingleKey(String rawPart) {
        List<Token> tokens = tokenize(rawPart, false);
        if (tokens.isEmpty()) return null;

        int end = tokens.size();
        Sort.Direction direction = Sort.Direction.ASC;
        if (tokens.get(end - 1).kind() == TokenKind.IDENT) {
            String last = tokens.get(end - 1).text().toUpperCase(Locale.ROOT);
            if (last.equals("ASC")) {
                direction = Sort.Direction.ASC;
                end--;
            } else if (last.equals("DESC")) {
                direction = Sort.Direction.DESC;
                end--;
            }
        }
        if (end <= 0) return null;

        String collation = null;
        if (end >= 2
                && tokens.get(end - 2).kind() == TokenKind.IDENT
                && tokens.get(end - 2).text().equalsIgnoreCase("COLLATE")
                && tokens.get(end - 1).kind() == TokenKind.IDENT) {
            collation = unquoteIdent(tokens.get(end - 1).text());
            end -= 2;
        }
        if (end <= 0) return null;

        int exprStart = tokens.getFirst().start();
        int exprEnd = tokens.get(end - 1).end();
        String expr = rawPart.substring(exprStart, exprEnd).trim();
        if (expr.isEmpty()) return null;
        return new ParsedKey(expr, collation, direction);
    }

    /**
     * Checks whether a raw key expression from a {@code CREATE INDEX} statement is simply a single column identifier
     * (possibly wrapped in quotes).
     *
     * @param expression raw key text
     * @return unquoted column name if it is a plain identifier, otherwise {@code null}
     */
    public static @Nullable String plainIdentifier(final @NotNull String expression) {
        List<Token> tokens = tokenize(expression, false);
        if (tokens.size() == 1 && tokens.getFirst().kind() == TokenKind.IDENT) {
            return unquoteIdent(tokens.getFirst().text());
        }
        return null;
    }

    private static List<Token> stripRedundantParens(List<Token> input) {
        List<Token> tokens = new ArrayList<>(input);
        boolean changed = true;
        while (changed) {
            changed = false;
            // 1. Strip outer parentheses wrapping the entire expression.
            while (tokens.size() >= 2
                    && tokens.getFirst().kind() == TokenKind.LPAREN
                    && findMatchingParen(tokens, 0) == tokens.size() - 1) {
                tokens = new ArrayList<>(tokens.subList(1, tokens.size() - 1));
                changed = true;
            }
            // 2. Strip double parens ((...)) and parens wrapping a single atom or single function argument.
            int[] matches = matchingParens(tokens);
            boolean[] remove = new boolean[tokens.size()];
            for (int i = 0; i < tokens.size(); i++) {
                if (tokens.get(i).kind() != TokenKind.LPAREN) continue;
                int close = matches[i];
                if (close < 0) continue;
                // Skip function call argument list parens: ident(...)
                boolean isCallParen = i > 0
                        && tokens.get(i - 1).kind() == TokenKind.IDENT
                        && !KEYWORDS.contains(tokens.get(i - 1).text());
                if (isCallParen) continue;

                // Directly redundant double parens: (( ... ))
                if (i > 0 && tokens.get(i - 1).kind() == TokenKind.LPAREN && matches[i - 1] == close + 1) {
                    remove[i] = true;
                    remove[close] = true;
                    changed = true;
                    continue;
                }
                // Redundant parens wrapping a single atom (identifier, literal, number).
                if (close == i + 2) {
                    TokenKind inner = tokens.get(i + 1).kind();
                    if (inner == TokenKind.IDENT || inner == TokenKind.STRING || inner == TokenKind.NUMBER) {
                        remove[i] = true;
                        remove[close] = true;
                        changed = true;
                        continue;
                    }
                }
                // Redundant parens wrapping an entire single argument inside a function call or list.
                if (i > 0 && close + 1 < tokens.size()) {
                    TokenKind before = tokens.get(i - 1).kind();
                    TokenKind after = tokens.get(close + 1).kind();
                    if ((before == TokenKind.LPAREN || before == TokenKind.COMMA)
                            && (after == TokenKind.RPAREN || after == TokenKind.COMMA)) {
                        remove[i] = true;
                        remove[close] = true;
                        changed = true;
                    }
                }
            }
            if (changed) {
                List<Token> next = new ArrayList<>(tokens.size());
                for (int i = 0; i < tokens.size(); i++) {
                    if (!remove[i]) next.add(tokens.get(i));
                }
                tokens = next;
            }
        }
        return tokens;
    }

    private static boolean needsSpace(Token prev, Token next) {
        if (prev.kind() == TokenKind.LPAREN
                || prev.kind() == TokenKind.DOT
                || next.kind() == TokenKind.RPAREN
                || next.kind() == TokenKind.COMMA
                || next.kind() == TokenKind.DOT) {
            return false;
        }
        if (next.kind() == TokenKind.LPAREN) {
            // Keep no space between function name and '(', but add space after keywords/operators.
            return prev.kind() != TokenKind.IDENT || KEYWORDS.contains(prev.text());
        }
        return true;
    }

    private static int findMatchingParen(List<Token> tokens, int openIndex) {
        int depth = 0;
        for (int i = openIndex; i < tokens.size(); i++) {
            if (tokens.get(i).kind() == TokenKind.LPAREN) depth++;
            else if (tokens.get(i).kind() == TokenKind.RPAREN) {
                depth--;
                if (depth == 0) return i;
            }
        }
        return -1;
    }

    private static int[] matchingParens(List<Token> tokens) {
        int[] matches = new int[tokens.size()];
        Arrays.fill(matches, -1);
        Deque<Integer> stack = new ArrayDeque<>();
        for (int i = 0; i < tokens.size(); i++) {
            if (tokens.get(i).kind() == TokenKind.LPAREN) {
                stack.push(i);
            } else if (tokens.get(i).kind() == TokenKind.RPAREN && !stack.isEmpty()) {
                int open = stack.pop();
                matches[open] = i;
                matches[i] = open;
            }
        }
        return matches;
    }

    private static String unquoteIdent(String text) {
        if (text.length() >= 2) {
            char first = text.charAt(0);
            char last = text.charAt(text.length() - 1);
            if (first == '"' && last == '"') {
                return text.substring(1, text.length() - 1).replace("\"\"", "\"");
            }
            if (first == '`' && last == '`') {
                return text.substring(1, text.length() - 1).replace("``", "`");
            }
            if (first == '[' && last == ']') {
                return text.substring(1, text.length() - 1);
            }
        }
        return text;
    }

    private static List<Token> tokenize(String sql, boolean normalize) {
        List<Token> tokens = new ArrayList<>();
        int n = sql.length();
        int i = 0;
        while (i < n) {
            char c = sql.charAt(i);
            if (Character.isWhitespace(c)) {
                i++;
                continue;
            }
            // Line comment --
            if (c == '-' && i + 1 < n && sql.charAt(i + 1) == '-') {
                i += 2;
                while (i < n && sql.charAt(i) != '\n') i++;
                continue;
            }
            // Block comment /* ... */
            if (c == '/' && i + 1 < n && sql.charAt(i + 1) == '*') {
                i += 2;
                while (i + 1 < n && !(sql.charAt(i) == '*' && sql.charAt(i + 1) == '/')) i++;
                i = Math.min(n, i + 2);
                continue;
            }
            if (c == '(') {
                tokens.add(new Token(TokenKind.LPAREN, "(", i, i + 1));
                i++;
                continue;
            }
            if (c == ')') {
                tokens.add(new Token(TokenKind.RPAREN, ")", i, i + 1));
                i++;
                continue;
            }
            if (c == ',') {
                tokens.add(new Token(TokenKind.COMMA, ",", i, i + 1));
                i++;
                continue;
            }
            if (c == '.') {
                tokens.add(new Token(TokenKind.DOT, ".", i, i + 1));
                i++;
                continue;
            }
            // Single-quoted string literal
            if (c == '\'') {
                int start = i++;
                while (i < n) {
                    if (sql.charAt(i) == '\'') {
                        if (i + 1 < n && sql.charAt(i + 1) == '\'') {
                            i += 2;
                        } else {
                            i++;
                            break;
                        }
                    } else {
                        i++;
                    }
                }
                if (normalize && !tokens.isEmpty()) {
                    Token prev = tokens.getLast();
                    if (prev.kind() == TokenKind.IDENT
                            && CHARSET_INTRODUCER.matcher(prev.text()).matches()
                            && prev.end() == start) {
                        tokens.removeLast();
                    }
                }
                tokens.add(new Token(TokenKind.STRING, sql.substring(start, i), start, i));
                continue;
            }
            // Quoted identifier ("...", `...`, [...])
            if (c == '"' || c == '`' || c == '[') {
                int start = i;
                char close = c == '[' ? ']' : c;
                i++;
                while (i < n) {
                    if (sql.charAt(i) == close) {
                        if (close != ']' && i + 1 < n && sql.charAt(i + 1) == close) {
                            i += 2;
                        } else {
                            i++;
                            break;
                        }
                    } else {
                        i++;
                    }
                }
                String raw = sql.substring(start, i);
                String text = normalize ? unquoteIdent(raw).toLowerCase(Locale.ROOT) : raw;
                tokens.add(new Token(TokenKind.IDENT, text, start, i));
                continue;
            }
            // Number
            if (Character.isDigit(c)) {
                int start = i;
                while (i < n && (Character.isDigit(sql.charAt(i)) || sql.charAt(i) == '.')) i++;
                tokens.add(new Token(TokenKind.NUMBER, sql.substring(start, i), start, i));
                continue;
            }
            // Bare identifier or keyword
            if (Character.isLetter(c) || c == '_') {
                int start = i;
                while (i < n
                        && (Character.isLetterOrDigit(sql.charAt(i)) || sql.charAt(i) == '_' || sql.charAt(i) == '$')) {
                    i++;
                }
                String raw = sql.substring(start, i);
                tokens.add(new Token(TokenKind.IDENT, normalize ? raw.toLowerCase(Locale.ROOT) : raw, start, i));
                continue;
            }
            // Multi-char operators
            int start = i;
            if (i + 1 < n) {
                String two = sql.substring(i, i + 2);
                if (two.equals("||") || two.equals("!=") || two.equals("<>") || two.equals("<=") || two.equals(">=")) {
                    tokens.add(new Token(TokenKind.OP, two, start, i + 2));
                    i += 2;
                    continue;
                }
            }
            tokens.add(new Token(TokenKind.OP, String.valueOf(c), start, i + 1));
            i++;
        }
        return tokens;
    }
}
