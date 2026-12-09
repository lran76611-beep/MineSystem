package com.minesystem.compat.ftb;

import com.mojang.logging.LogUtils;
import net.minecraft.nbt.ByteTag;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.DoubleTag;
import net.minecraft.nbt.FloatTag;
import net.minecraft.nbt.IntTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.LongTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import org.slf4j.Logger;

/**
 * A reader for the SNBT dialect FTB Quests writes.
 *
 * <p>Written because the game's own reader cannot read these files: FTB separates a compound's
 * fields with newlines and no commas, while vanilla's {@code TagParser} insists on the comma. The
 * difference is not cosmetic - a chapter file that parses in FTB fails in the game's parser at the
 * second field, which is exactly what happened the first time this was tried. Rather than rewriting
 * the pack's files (they belong to the pack), this reads them as written.
 *
 * <p>The dialect, as FTB's own library accepts it: unquoted keys, newline- or comma-separated
 * fields, trailing commas, {@code //} line comments, and the numeric suffixes {@code b}/{@code s}/
 * {@code L}/{@code f}/{@code d} (with or without a decimal point). Nested compounds and lists are
 * the same in both dialects.
 *
 * <p>Deliberately not a general SNBT implementation: it produces the tag types this import needs
 * and reports a clear error for anything it does not understand, so a file it cannot read is
 * skipped rather than half-read.
 */
final class Snbt {

    private static final Logger LOGGER = LogUtils.getLogger();

    private final String text;
    private int pos;

    private Snbt(String text) {
        this.text = text;
    }

    /** Parses one compound, which is what every FTB quest file is. */
    static CompoundTag parse(String text) {
        Snbt reader = new Snbt(text);
        reader.skipSpaceAndComments();
        Tag tag = reader.readValue();
        if (!(tag instanceof CompoundTag compound)) {
            throw new IllegalArgumentException("expected a compound at the top level");
        }
        return compound;
    }

    // ---- values ------------------------------------------------------------

    private Tag readValue() {
        skipSpaceAndComments();
        if (pos >= text.length()) throw new IllegalArgumentException("unexpected end of input");
        char c = text.charAt(pos);
        if (c == '{') return readCompound();
        if (c == '[') return readList();
        if (c == '"' || c == '\'') return StringTag.valueOf(readQuoted());
        String word = readBareWord();
        if (word.isEmpty()) throw new IllegalArgumentException("unexpected '" + c + "' at " + pos);
        return scalar(word);
    }

    private CompoundTag readCompound() {
        expect('{');
        CompoundTag compound = new CompoundTag();
        while (true) {
            skipSpaceAndComments();
            if (peek() == '}') {
                pos++;
                return compound;
            }
            if (pos >= text.length()) throw new IllegalArgumentException("unterminated compound");
            String key = readKey();
            skipSpaceAndComments();
            expect(':');
            compound.put(key, readValue());
            skipSpaceAndComments();
            // A comma is optional in this dialect; anything else is left for the next round.
            if (peek() == ',') pos++;
        }
    }

    private ListTag readList() {
        expect('[');
        ListTag list = new ListTag();
        byte elementType = 0;
        while (true) {
            skipSpaceAndComments();
            if (peek() == ']') {
                pos++;
                return list;
            }
            if (pos >= text.length()) throw new IllegalArgumentException("unterminated list");
            Tag value = readValue();
            if (elementType == 0) {
                elementType = value.getId();
                list.add(value);
            } else if (value.getId() == elementType) {
                list.add(value);
            } else if (isNumeric(elementType) && isNumeric(value.getId())) {
                // A mixed numeric list is still a numeric list; the first element decides the type.
                list.add(coerce(value, elementType));
            } else {
                // Mixed types cannot be one ListTag. Reported rather than throwing, because one
                // odd entry should not cost the file - but named, so it is not a silent loss.
                LOGGER.warn("[minesystem] SNBT: skipping a {} in a list of {}",
                        value.getId(), elementType);
            }
            skipSpaceAndComments();
            if (peek() == ',') pos++;
        }
    }

    private static boolean isNumeric(byte type) {
        return type == Tag.TAG_BYTE || type == Tag.TAG_SHORT || type == Tag.TAG_INT
                || type == Tag.TAG_LONG || type == Tag.TAG_FLOAT || type == Tag.TAG_DOUBLE;
    }

    private static Tag coerce(Tag value, byte type) {
        double number = value instanceof net.minecraft.nbt.NumericTag numeric ? numeric.getAsDouble() : 0;
        return switch (type) {
            case Tag.TAG_BYTE -> ByteTag.valueOf((byte) number);
            case Tag.TAG_INT -> IntTag.valueOf((int) number);
            case Tag.TAG_LONG -> LongTag.valueOf((long) number);
            case Tag.TAG_FLOAT -> FloatTag.valueOf((float) number);
            default -> DoubleTag.valueOf(number);
        };
    }

    private String readKey() {
        skipSpaceAndComments();
        char c = peek();
        if (c == '"' || c == '\'') return readQuoted();
        // Unquoted keys are the norm in this dialect; a namespaced key keeps its colon, which is
        // why a key runs until a whitespace or a real separator rather than until any colon.
        int start = pos;
        while (pos < text.length()) {
            char ch = text.charAt(pos);
            if (ch == ':' && !isNamespacedKey(start)) break;
            if (Character.isWhitespace(ch) || ch == '}' || ch == ',' || ch == '{' || ch == '[') break;
            pos++;
        }
        if (pos == start) throw new IllegalArgumentException("empty key at " + pos);
        return text.substring(start, pos);
    }

    /** True when the run from {@code start} looks like {@code namespace:path} rather than a key. */
    private boolean isNamespacedKey(int start) {
        String sofar = text.substring(start, pos);
        if (sofar.isEmpty() || sofar.contains("\"")) return false;
        // "ftbquests:custom_data" is a key; "count:" is a separator. A key with a colon only ever
        // appears quoted or with a slash after it, which is what this distinguishes.
        int next = pos + 1;
        return next < text.length() && (text.charAt(next) == '/' || text.charAt(next) == '"');
    }

    private String readQuoted() {
        char quote = text.charAt(pos++);
        StringBuilder out = new StringBuilder();
        while (pos < text.length()) {
            char c = text.charAt(pos++);
            if (c == quote) return out.toString();
            if (c == '\\' && pos < text.length()) {
                char escaped = text.charAt(pos++);
                switch (escaped) {
                    case 'n' -> out.append('\n');
                    case 't' -> out.append('\t');
                    case 'r' -> out.append('\r');
                    default -> out.append(escaped);
                }
                continue;
            }
            out.append(c);
        }
        throw new IllegalArgumentException("unterminated string");
    }

    private String readBareWord() {
        int start = pos;
        while (pos < text.length()) {
            char c = text.charAt(pos);
            if (Character.isWhitespace(c) || c == ',' || c == '}' || c == ']' || c == '{' || c == '['
                    || c == ':') {
                break;
            }
            pos++;
        }
        return text.substring(start, pos);
    }

    /** A number (with its suffix), a boolean, or a bare string. */
    private static Tag scalar(String word) {
        if (word.equals("true")) return ByteTag.valueOf((byte) 1);
        if (word.equals("false")) return ByteTag.valueOf((byte) 0);
        if (word.length() > 1) {
            char last = word.charAt(word.length() - 1);
            String body = Character.toLowerCase(last) == 'b' || last == 's' || last == 'L'
                    || last == 'f' || last == 'd' || last == 'F' || last == 'D'
                    ? word.substring(0, word.length() - 1) : word;
            if (isNumber(body)) {
                try {
                    return switch (last) {
                        case 'b', 'B' -> ByteTag.valueOf((byte) Double.parseDouble(body));
                        case 's', 'S' -> net.minecraft.nbt.ShortTag.valueOf((short) Double.parseDouble(body));
                        case 'L' -> LongTag.valueOf((long) Double.parseDouble(body));
                        case 'f', 'F' -> FloatTag.valueOf((float) Double.parseDouble(body));
                        case 'd', 'D' -> DoubleTag.valueOf(Double.parseDouble(body));
                        default -> integerOrDouble(body);
                    };
                } catch (NumberFormatException e) {
                    throw new IllegalArgumentException("bad number '" + word + "'");
                }
            }
        }
        if (isNumber(word)) return integerOrDouble(word);
        // An unquoted word that is not a number is a plain string, which some files rely on.
        return StringTag.valueOf(word);
    }

    /** Keeps an integer an integer: {@code 8} is an int, {@code 8.0} is a double. */
    private static Tag integerOrDouble(String body) {
        boolean fractional = body.indexOf('.') >= 0 || body.indexOf('e') >= 0 || body.indexOf('E') >= 0;
        if (!fractional) {
            try {
                return IntTag.valueOf(Integer.parseInt(body));
            } catch (NumberFormatException tooBig) {
                return LongTag.valueOf(Long.parseLong(body));
            }
        }
        return DoubleTag.valueOf(Double.parseDouble(body));
    }

    private static boolean isNumber(String word) {
        if (word.isEmpty()) return false;
        int start = word.charAt(0) == '-' || word.charAt(0) == '+' ? 1 : 0;
        if (start >= word.length()) return false;
        boolean digitSeen = false;
        for (int i = start; i < word.length(); i++) {
            char c = word.charAt(i);
            if (Character.isDigit(c)) digitSeen = true;
            else if (c != '.' && c != 'e' && c != 'E' && c != '-' && c != '+') return false;
        }
        return digitSeen;
    }

    // ---- scanning ----------------------------------------------------------

    private char peek() {
        return pos < text.length() ? text.charAt(pos) : '\0';
    }

    private void expect(char c) {
        if (peek() != c) {
            throw new IllegalArgumentException("expected '" + c + "' at " + pos);
        }
        pos++;
    }

    /** Whitespace, and the {@code //} comments this dialect allows. */
    private void skipSpaceAndComments() {
        while (pos < text.length()) {
            char c = text.charAt(pos);
            if (Character.isWhitespace(c)) {
                pos++;
                continue;
            }
            if (c == '/' && pos + 1 < text.length() && text.charAt(pos + 1) == '/') {
                while (pos < text.length() && text.charAt(pos) != '\n') pos++;
                continue;
            }
            return;
        }
    }
}