package dev.pulse.installer;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Small dependency-free JSON reader/writer used to preserve the launcher's existing profiles. */
final class Json {
    private Json() {
    }

    static Object parse(String text) {
        Parser parser = new Parser(text);
        Object value = parser.value();
        parser.space();
        if (!parser.end()) throw parser.error("Unexpected trailing content");
        return value;
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> object(Object value) {
        if (!(value instanceof Map)) throw new IllegalArgumentException("Expected a JSON object");
        return (Map<String, Object>) value;
    }

    static String write(Object value) {
        StringBuilder out = new StringBuilder();
        write(value, out, 0);
        out.append('\n');
        return out.toString();
    }

    private static void write(Object value, StringBuilder out, int indent) {
        if (value == null) {
            out.append("null");
        } else if (value instanceof String s) {
            quote(s, out);
        } else if (value instanceof Boolean || value instanceof BigDecimal) {
            out.append(value);
        } else if (value instanceof Number n) {
            out.append(n);
        } else if (value instanceof Map<?, ?> map) {
            out.append('{');
            if (!map.isEmpty()) {
                int i = 0;
                for (Map.Entry<?, ?> entry : map.entrySet()) {
                    if (!(entry.getKey() instanceof String key)) throw new IllegalArgumentException("JSON key is not a string");
                    out.append('\n');
                    pad(out, indent + 2);
                    quote(key, out);
                    out.append(": ");
                    write(entry.getValue(), out, indent + 2);
                    if (++i < map.size()) out.append(',');
                }
                out.append('\n');
                pad(out, indent);
            }
            out.append('}');
        } else if (value instanceof List<?> list) {
            out.append('[');
            if (!list.isEmpty()) {
                for (int i = 0; i < list.size(); i++) {
                    out.append('\n');
                    pad(out, indent + 2);
                    write(list.get(i), out, indent + 2);
                    if (i + 1 < list.size()) out.append(',');
                }
                out.append('\n');
                pad(out, indent);
            }
            out.append(']');
        } else {
            throw new IllegalArgumentException("Cannot encode " + value.getClass().getName() + " as JSON");
        }
    }

    private static void quote(String value, StringBuilder out) {
        out.append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\b' -> out.append("\\b");
                case '\f' -> out.append("\\f");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 0x20) out.append(String.format("\\u%04x", (int) c));
                    else out.append(c);
                }
            }
        }
        out.append('"');
    }

    private static void pad(StringBuilder out, int count) {
        out.append(" ".repeat(count));
    }

    private static final class Parser {
        private final String text;
        private int at;

        private Parser(String text) {
            this.text = text;
            if (!text.isEmpty() && text.charAt(0) == '\uFEFF') at = 1;
        }

        private boolean end() {
            return at == text.length();
        }

        private IllegalArgumentException error(String message) {
            return new IllegalArgumentException(message + " at character " + at);
        }

        private void space() {
            while (!end() && Character.isWhitespace(text.charAt(at))) at++;
        }

        private char take() {
            if (end()) throw error("Unexpected end of JSON");
            return text.charAt(at++);
        }

        private void expect(char expected) {
            if (take() != expected) throw error("Expected '" + expected + "'");
        }

        private Object value() {
            space();
            if (end()) throw error("Expected a value");
            return switch (text.charAt(at)) {
                case '{' -> objectValue();
                case '[' -> arrayValue();
                case '"' -> stringValue();
                case 't' -> literal("true", Boolean.TRUE);
                case 'f' -> literal("false", Boolean.FALSE);
                case 'n' -> literal("null", null);
                default -> numberValue();
            };
        }

        private Object literal(String literal, Object value) {
            if (!text.regionMatches(at, literal, 0, literal.length())) throw error("Expected " + literal);
            at += literal.length();
            return value;
        }

        private Map<String, Object> objectValue() {
            expect('{');
            Map<String, Object> result = new LinkedHashMap<>();
            space();
            if (!end() && text.charAt(at) == '}') {
                at++;
                return result;
            }
            while (true) {
                space();
                if (end() || text.charAt(at) != '"') throw error("Expected an object key");
                String key = stringValue();
                space();
                expect(':');
                result.put(key, value());
                space();
                char delimiter = take();
                if (delimiter == '}') return result;
                if (delimiter != ',') throw error("Expected ',' or '}'");
            }
        }

        private List<Object> arrayValue() {
            expect('[');
            List<Object> result = new ArrayList<>();
            space();
            if (!end() && text.charAt(at) == ']') {
                at++;
                return result;
            }
            while (true) {
                result.add(value());
                space();
                char delimiter = take();
                if (delimiter == ']') return result;
                if (delimiter != ',') throw error("Expected ',' or ']'");
            }
        }

        private String stringValue() {
            expect('"');
            StringBuilder result = new StringBuilder();
            while (true) {
                char c = take();
                if (c == '"') return result.toString();
                if (c == '\\') {
                    char escaped = take();
                    switch (escaped) {
                        case '"', '\\', '/' -> result.append(escaped);
                        case 'b' -> result.append('\b');
                        case 'f' -> result.append('\f');
                        case 'n' -> result.append('\n');
                        case 'r' -> result.append('\r');
                        case 't' -> result.append('\t');
                        case 'u' -> {
                            if (at + 4 > text.length()) throw error("Incomplete Unicode escape");
                            try {
                                result.append((char) Integer.parseInt(text.substring(at, at + 4), 16));
                            } catch (NumberFormatException e) {
                                throw error("Invalid Unicode escape");
                            }
                            at += 4;
                        }
                        default -> throw error("Invalid escape sequence");
                    }
                } else {
                    if (c < 0x20) throw error("Unescaped control character in string");
                    result.append(c);
                }
            }
        }

        private BigDecimal numberValue() {
            int start = at;
            if (!end() && text.charAt(at) == '-') at++;
            digits();
            if (!end() && text.charAt(at) == '.') {
                at++;
                digits();
            }
            if (!end() && (text.charAt(at) == 'e' || text.charAt(at) == 'E')) {
                at++;
                if (!end() && (text.charAt(at) == '+' || text.charAt(at) == '-')) at++;
                digits();
            }
            if (start == at) throw error("Expected a value");
            try {
                return new BigDecimal(text.substring(start, at));
            } catch (NumberFormatException e) {
                throw error("Invalid number");
            }
        }

        private void digits() {
            int start = at;
            while (!end() && Character.isDigit(text.charAt(at))) at++;
            if (start == at) throw error("Expected a digit");
        }
    }
}
