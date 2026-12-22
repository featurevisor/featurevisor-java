package com.featurevisor.schemas;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * Schema patterns, written for JavaScript's {@code RegExp} with the {@code u}
 * flag, compiled to mean the same in {@code java.util.regex}. Both read code
 * points, so {@code ^.$} takes an emoji in each. Without the rewrites, Java's
 * {@code $} matches before a final line break, its {@code \s} misses Unicode
 * spaces, its {@code .} refuses U+0085 and its {@code [} nests classes. What
 * the {@code u} flag rejects, such as an escaped letter without a meaning or a
 * lone brace, does not compile here either, so it fails every value as it
 * does in JavaScript.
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
    /** The most patterns kept, compiled or failed, so patterns a datafile never repeats cannot grow it. */
    static final int MAX_CACHED = 4096;

    static int cached() {
        return CACHE.size();
    }

    /** The most characters a match reads before it gives up, which no pattern a schema carries needs. */
    private static final long MATCH_LIMIT = 5_000_000L;

    /** Text that stops a match that backtracks without end, which then matches nothing. */
    private static final class Limited implements CharSequence {
        private final CharSequence text;
        private long reads;

        Limited(CharSequence text) {
            this.text = text;
        }

        @Override public int length() { return text.length(); }

        @Override public char charAt(int index) {
            if (++reads > MATCH_LIMIT) throw new IllegalStateException("The pattern took too long to match");
            return text.charAt(index);
        }

        @Override public CharSequence subSequence(int start, int end) { return new Limited(text.subSequence(start, end)); }

        @Override public String toString() { return text.toString(); }
    }

    /** Whether a pattern is found in text, and not when matching it takes more than a bounded number of reads. */
    static boolean finds(Pattern pattern, String text) {
        try {
            return pattern.matcher(new Limited(text)).find();
        } catch (IllegalStateException tooLong) {
            return false;
        }
    }

    /** The pattern compiled, or null when Java cannot compile it. */
    static Pattern compile(String source) {
        Object cached = CACHE.get(source);
        if (cached == null) {
            try {
                cached = Pattern.compile(translate(source));
            } catch (IllegalArgumentException failed) {
                cached = FAILED;
            }
            // Failures too, and never more than the bound, which a check and a put apart could pass.
            // Past the bound it starts again, so patterns a request names cannot be compiled on every call forever.
            synchronized (CACHE) {
                if (CACHE.size() >= MAX_CACHED) CACHE.clear();
                CACHE.put(source, cached);
            }
        }
        return cached == FAILED ? null : (Pattern) cached;
    }

    /** Characters the {@code u} flag lets an escape name as themselves, besides {@code -} in a class. */
    private static final String SYNTAX = "^$\\.*+?()[]{}|/";

    private static final int NO_ATOM = 0;
    private static final int CHARACTER = 1;
    private static final int CLASS_ESCAPE = 2;

    private static IllegalArgumentException unsupported(String what) {
        return new IllegalArgumentException("Not a pattern with the u flag: " + what);
    }

    private static boolean isHex(String source, int from, int count) {
        if (from + count > source.length()) return false;
        for (int index = from; index < from + count; index++) {
            if (Character.digit(source.charAt(index), 16) == -1) return false;
        }
        return true;
    }

    /** JavaScript's pattern in Java's syntax. */
    static String translate(String source) {
        StringBuilder out = new StringBuilder();
        boolean inClass = false;
        // The class's last item, which a dash can make the low end of a range, and whether one waits for its high end.
        int lastAtom = NO_ATOM;
        boolean rangePending = false;
        int length = source.length();
        for (int index = 0; index < length; index++) {
            char current = source.charAt(index);
            if (current == '\\') {
                if (index + 1 >= length) throw unsupported("a trailing backslash");
                char code = source.charAt(++index);
                boolean classEscape = "dDwWsS".indexOf(code) != -1;
                if (inClass) {
                    int atom = classEscape ? CLASS_ESCAPE : CHARACTER;
                    if (rangePending) {
                        // `u` lets no class, such as `\d`, bound a range.
                        if (atom == CLASS_ESCAPE || lastAtom == CLASS_ESCAPE) throw unsupported("a range from a class");
                        lastAtom = NO_ATOM;
                        rangePending = false;
                    } else lastAtom = atom;
                }
                switch (code) {
                    case 'd': out.append(inClass ? "0-9" : "[0-9]"); break;
                    case 'D': out.append(inClass ? NOT_DIGITS : "[^0-9]"); break;
                    case 'w': out.append(inClass ? "A-Za-z0-9_" : "[A-Za-z0-9_]"); break;
                    case 'W': out.append(inClass ? NOT_WORD : "[^A-Za-z0-9_]"); break;
                    case 's': out.append(inClass ? SPACES : "[" + SPACES + "]"); break;
                    case 'S': out.append(inClass ? NOT_SPACES : "[^" + SPACES + "]"); break;
                    case 'v': out.append("\\x0B"); break;
                    case 'b': out.append(inClass ? "\\x08" : "\\b"); break;
                    case 'B':
                        if (inClass) throw unsupported("\\B in a class");
                        out.append("\\B");
                        break;
                    case 'n': case 'r': case 't': case 'f': out.append('\\').append(code); break;
                    case 'c':
                        if (index + 1 >= length || !isAsciiLetter(source.charAt(index + 1))) throw unsupported("\\c");
                        out.append("\\c").append(source.charAt(++index));
                        break;
                    case 'x':
                        if (!isHex(source, index + 1, 2)) throw unsupported("\\x");
                        out.append("\\x").append(source, index + 1, index + 3);
                        index += 2;
                        break;
                    case 'u':
                        if (isHex(source, index + 1, 4)) {
                            out.append("\\u").append(source, index + 1, index + 5);
                            index += 4;
                        } else if (index + 1 < length && source.charAt(index + 1) == '{') {
                            int end = source.indexOf('}', index + 2);
                            if (end == -1 || end == index + 2 || !isHex(source, index + 2, end - index - 2)) throw unsupported("\\u{}");
                            out.append("\\x{").append(source, index + 2, end).append('}');
                            index = end;
                        } else throw unsupported("\\u");
                        break;
                    case '0':
                        if (index + 1 < length && Character.isDigit(source.charAt(index + 1))) throw unsupported("\\0 before a digit");
                        out.append("\\x00");
                        break;
                    default:
                        if (code >= '1' && code <= '9') {
                            // A back reference, which lint refuses in delivered schemas.
                            out.append('\\').append(code);
                        } else if (SYNTAX.indexOf(code) != -1 || (inClass && code == '-')) {
                            out.append('\\').append(code);
                        } else {
                            // `u` rejects an escape without a meaning, such as `\a` or `\-` outside a class.
                            throw unsupported("\\" + code);
                        }
                }
                continue;
            }
            if (inClass) {
                if (current == ']') inClass = false;
                else if (current == '-' && lastAtom != NO_ATOM && !rangePending
                    && index + 1 < length && source.charAt(index + 1) != ']') {
                    rangePending = true;
                } else if (rangePending) {
                    if (lastAtom == CLASS_ESCAPE) throw unsupported("a range from a class");
                    lastAtom = NO_ATOM;
                    rangePending = false;
                } else lastAtom = CHARACTER;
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
                        lastAtom = NO_ATOM;
                        rangePending = false;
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
                    if (end == -1) throw unsupported("a lone {");
                    out.append(source, index, end + 1);
                    index = end;
                    break;
                }
                case '}': throw unsupported("a lone }");
                case ']': throw unsupported("a lone ]");
                default: out.append(current);
            }
        }
        return out.toString();
    }

    private static boolean isAsciiLetter(char c) {
        return (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z');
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
