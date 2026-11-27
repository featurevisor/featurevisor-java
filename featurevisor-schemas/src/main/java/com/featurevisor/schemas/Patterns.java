package com.featurevisor.schemas;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * Schema patterns, written for JavaScript's {@code RegExp} without flags,
 * compiled to mean the same in {@code java.util.regex}. Without the rewrites,
 * Java's {@code $} matches before a final line break, its {@code \s} misses
 * Unicode spaces, its {@code .} refuses U+0085, its {@code [} nests classes and
 * its {@code {} fails where JavaScript reads a literal brace.
 *
 * <p>One difference stays: JavaScript without flags reads a string in UTF-16
 * units, so {@code ^.$} refuses an emoji there and accepts it here.
 */
final class Patterns {
    private Patterns() {}

    /** JavaScript's whitespace and line terminators, for {@code \s}. */
    private static final String SPACES = "\\t\\n\\x0B\\f\\r \\x{A0}\\x{1680}\\x{2000}-\\x{200A}\\x{2028}\\x{2029}\\x{202F}\\x{205F}\\x{3000}\\x{FEFF}";
    /** Everything else, for {@code \S} inside a class. */
    private static final String NOT_SPACES = "\\x{0}-\\x{8}\\x{E}-\\x{1F}\\x{21}-\\x{9F}\\x{A1}-\\x{167F}\\x{1681}-\\x{1FFF}"
        + "\\x{200B}-\\x{2027}\\x{202A}-\\x{202E}\\x{2030}-\\x{205E}\\x{2060}-\\x{2FFF}\\x{3001}-\\x{FEFE}\\x{FF00}-\\x{10FFFF}";
    private static final String NOT_DIGITS = "\\x{0}-\\x{2F}\\x{3A}-\\x{10FFFF}";
    private static final String NOT_WORD = "\\x{0}-\\x{2F}\\x{3A}-\\x{40}\\x{5B}-\\x{5E}\\x{60}\\x{7B}-\\x{10FFFF}";

    private static final Object FAILED = new Object();
    private static final Map<String, Object> CACHE = new ConcurrentHashMap<>();

    /** The pattern compiled, or null when Java cannot compile it. */
    static Pattern compile(String source) {
        Object cached = CACHE.get(source);
        if (cached == null) {
            try {
                cached = Pattern.compile(translate(source));
            } catch (IllegalArgumentException failed) {
                cached = FAILED;
            }
            if (CACHE.size() < 4096) CACHE.put(source, cached);
        }
        return cached == FAILED ? null : (Pattern) cached;
    }

    /** JavaScript's pattern in Java's syntax. */
    static String translate(String source) {
        StringBuilder out = new StringBuilder();
        boolean inClass = false;
        int length = source.length();
        for (int index = 0; index < length; index++) {
            char current = source.charAt(index);
            if (current == '\\' && index + 1 < length) {
                char code = source.charAt(++index);
                switch (code) {
                    case 'd': out.append(inClass ? "0-9" : "[0-9]"); break;
                    case 'D': out.append(inClass ? NOT_DIGITS : "[^0-9]"); break;
                    case 'w': out.append(inClass ? "A-Za-z0-9_" : "[A-Za-z0-9_]"); break;
                    case 'W': out.append(inClass ? NOT_WORD : "[^A-Za-z0-9_]"); break;
                    case 's': out.append(inClass ? SPACES : "[" + SPACES + "]"); break;
                    case 'S': out.append(inClass ? NOT_SPACES : "[^" + SPACES + "]"); break;
                    case 'v': out.append("\\x0B"); break;
                    case 'b': out.append(inClass ? "\\x08" : "\\b"); break;
                    case 'B': out.append(inClass ? "B" : "\\B"); break;
                    case 'n': case 'r': case 't': case 'f': out.append('\\').append(code); break;
                    case 'c': case 'x': case 'u': out.append('\\').append(code); break;
                    case '0':
                        if (index + 1 < length && Character.isDigit(source.charAt(index + 1))) out.append("\\0");
                        else out.append("\\x00");
                        break;
                    default:
                        if (Character.isDigit(code)) {
                            // A back reference, which lint refuses in delivered schemas.
                            out.append('\\').append(code);
                        } else if (Character.isLetter(code)) {
                            // Without flags JavaScript reads an unknown escape, such as `\p`, as the letter.
                            out.append(code);
                        } else {
                            out.append('\\').append(code);
                        }
                }
                continue;
            }
            if (inClass) {
                if (current == ']') inClass = false;
                // Java nests classes on `[` and intersects them on `&&`, where JavaScript reads the characters.
                if (current == '[' || current == '&') out.append('\\');
                out.append(current);
                continue;
            }
            switch (current) {
                case '[':
                    if (source.startsWith("[^]", index)) {
                        // Any character, as JavaScript reads an empty negated class.
                        out.append("[\\x{0}-\\x{10FFFF}]");
                        index += 2;
                    } else if (source.startsWith("[]", index)) {
                        // Nothing, as JavaScript reads an empty class.
                        out.append("(?!)");
                        index += 1;
                    } else {
                        inClass = true;
                        out.append('[');
                        if (index + 1 < length && source.charAt(index + 1) == '^') {
                            out.append('^');
                            index++;
                        }
                    }
                    break;
                case '.': out.append("[^\\n\\r\\x{2028}\\x{2029}]"); break;
                case '$': out.append("\\z"); break;
                case '{': {
                    int end = quantifierEnd(source, index);
                    if (end == -1) out.append("\\{");
                    else {
                        out.append(source, index, end + 1);
                        index = end;
                    }
                    break;
                }
                case '}': out.append("\\}"); break;
                default: out.append(current);
            }
        }
        return out.toString();
    }

    /** Where a `{` that starts `{n}`, `{n,}` or `{n,m}` ends, which JavaScript reads as a quantifier, or -1. */
    private static int quantifierEnd(String source, int start) {
        int index = start + 1;
        int digits = 0;
        while (index < source.length() && Character.isDigit(source.charAt(index))) { index++; digits++; }
        if (digits == 0 || index >= source.length()) return -1;
        if (source.charAt(index) == '}') return index;
        if (source.charAt(index) != ',') return -1;
        index++;
        while (index < source.length() && Character.isDigit(source.charAt(index))) index++;
        return index < source.length() && source.charAt(index) == '}' ? index : -1;
    }
}
