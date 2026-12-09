package com.minesystem.activity;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** Versioned, bounded local-only storage for activity snapshots. Call on the serial IO worker. */
public final class ActivityMemoryStore {
    private static final int MAX_BYTES = 256 * 1024;
    private static final Set<String> ROOT_FIELDS = Set.of("version", "current", "previous");
    private static final Set<String> SNAPSHOT_FIELDS = Set.of("startedAt", "endedAt", "recent", "totals", "incomplete");
    private static final Set<String> EVENT_FIELDS = Set.of("kind", "subject", "firstAt", "lastAt", "amount", "occurrences", "source");

    public record Archive(ActivitySnapshot current, ActivitySnapshot previous) { }

    private static final class Identity {
        final Object fileKey;
        final long size;
        final long modified;
        final byte[] hash;

        Identity(BasicFileAttributes attributes, byte[] bytes) {
            this.fileKey = attributes.fileKey();
            this.size = attributes.size();
            this.modified = attributes.lastModifiedTime().toMillis();
            this.hash = sha256(bytes);
        }

        boolean matches(Identity other) {
            return other != null && Objects.equals(fileKey, other.fileKey) && size == other.size
                    && modified == other.modified && MessageDigest.isEqual(hash, other.hash);
        }
    }

    private final Path file;
    private final Path slot;
    private final Object slotKey;
    private final long slotCreated;
    private final Path slotRealPath;
    private Archive archive;
    private Identity expected;
    private boolean valid;
    private boolean stale;

    private ActivityMemoryStore(Path file) {
        this.file = file.toAbsolutePath().normalize();
        this.slot = inferSlot(this.file);
        this.archive = new Archive(null, null);
        Object foundKey = null;
        long foundCreated = 0;
        Path foundReal = null;
        boolean safe = safeAncestors(this.file, true) && Files.isDirectory(slot, LinkOption.NOFOLLOW_LINKS)
                && !Files.isSymbolicLink(slot);
        if (safe) {
            try {
                BasicFileAttributes attributes = Files.readAttributes(slot, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                foundKey = attributes.fileKey();
                foundCreated = attributes.creationTime().toMillis();
                foundReal = slot.toRealPath(LinkOption.NOFOLLOW_LINKS);
            } catch (IOException | RuntimeException failure) {
                safe = false;
            }
        }
        this.slotKey = foundKey;
        this.slotCreated = foundCreated;
        this.slotRealPath = foundReal;
        if (!safe) {
            valid = false;
            return;
        }
        try {
            if (!Files.exists(this.file, LinkOption.NOFOLLOW_LINKS)) {
                expected = null;
                valid = true;
                return;
            }
            if (Files.isSymbolicLink(this.file)) return;
            BasicFileAttributes attributes = Files.readAttributes(this.file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!attributes.isRegularFile() || attributes.size() > MAX_BYTES) return;
            byte[] bytes = readBounded(this.file);
            if (bytes.length > MAX_BYTES || bytes.length != attributes.size()) return;
            Archive decoded = decode(bytes);
            expected = new Identity(attributes, bytes);
            archive = decoded;
            valid = true;
        } catch (IOException | RuntimeException malformedOrUnreadable) {
            valid = false;
        }
    }

    public static Path fileFor(Path slot, UUID playerUUID, String persona) {
        Objects.requireNonNull(slot, "slot");
        Objects.requireNonNull(playerUUID, "playerUUID");
        Objects.requireNonNull(persona, "persona");
        String digest = hex(sha256(persona.getBytes(StandardCharsets.UTF_8)));
        return slot.toAbsolutePath().normalize().resolve("activity-memory")
                .resolve(playerUUID.toString()).resolve(digest + ".json");
    }

    public static ActivityMemoryStore open(Path path) {
        return new ActivityMemoryStore(Objects.requireNonNull(path, "path"));
    }

    public synchronized Archive archive() { return archive; }

    public synchronized boolean writable() {
        if (!valid || stale || !slotMatches() || !safeAncestors(file, true) || !writableParent()) return false;
        if (!liveTargetMatches()) {
            stale = true;
            return false;
        }
        return true;
    }

    public synchronized boolean save(Archive replacement) {
        if (replacement == null || !writable()) return false;
        byte[] bytes;
        try {
            bytes = encode(replacement);
        } catch (RuntimeException invalidArchive) {
            return false;
        }
        if (bytes.length > MAX_BYTES) return false;
        Path parent = file.getParent();
        Path temporary = null;
        try {
            if (!slotMatches() || !safeAncestors(file, false) || !liveTargetMatches()) return false;
            if (!ensureParentDirectories()) return false;
            temporary = Files.createTempFile(parent, ".activity-memory-", ".tmp");
            try (SeekableByteChannel channel = Files.newByteChannel(temporary,
                    Set.of(StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING, LinkOption.NOFOLLOW_LINKS))) {
                ByteBuffer buffer = ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) channel.write(buffer);
                if (channel instanceof FileChannel fileChannel) fileChannel.force(true);
            }
            if (!slotMatches() || !safeAncestors(file, true) || !liveTargetMatches()) {
                stale = true;
                return false;
            }
            BasicFileAttributes temporaryAttributes = Files.readAttributes(temporary, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            Identity nextIdentity = new Identity(temporaryAttributes, bytes);
            try {
                Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException unsupported) {
                return false;
            }
            temporary = null;
            expected = nextIdentity;
            archive = replacement;
            valid = true;
            stale = false;
            return true;
        } catch (IOException | RuntimeException failure) {
            return false;
        } finally {
            if (temporary != null) {
                try { Files.deleteIfExists(temporary); } catch (IOException ignored) { }
            }
        }
    }

    private boolean writableParent() {
        Path parent = file.getParent();
        while (parent != null && parent.startsWith(slot)
                && !Files.exists(parent, LinkOption.NOFOLLOW_LINKS)) parent = parent.getParent();
        return parent != null && parent.startsWith(slot) && !Files.isSymbolicLink(parent)
                && Files.isDirectory(parent, LinkOption.NOFOLLOW_LINKS) && Files.isWritable(parent);
    }


    private boolean slotMatches() {
        if (slotRealPath == null || !Files.isDirectory(slot, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(slot)) return false;
        try {
            BasicFileAttributes current = Files.readAttributes(slot, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (slotKey != null) return slotKey.equals(current.fileKey()) && slotRealPath.equals(slot.toRealPath(LinkOption.NOFOLLOW_LINKS));
            return slotCreated == current.creationTime().toMillis() && slotRealPath.equals(slot.toRealPath(LinkOption.NOFOLLOW_LINKS));
        } catch (IOException | RuntimeException failure) {
            return false;
        }
    }

    private boolean ensureParentDirectories() throws IOException {
        if (!slotMatches()) return false;
        Path relative = slot.relativize(file.getParent());
        Path current = slot;
        for (Path component : relative) {
            if (!slotMatches()) return false;
            current = current.resolve(component);
            if (Files.exists(current, LinkOption.NOFOLLOW_LINKS)) {
                if (Files.isSymbolicLink(current) || !Files.isDirectory(current, LinkOption.NOFOLLOW_LINKS)) return false;
            } else {
                Files.createDirectory(current);
            }
        }
        return slotMatches() && safeAncestors(file, false);
    }
    private boolean liveTargetMatches() {
        try {
            if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) return expected == null;
            if (Files.isSymbolicLink(file) || expected == null) return false;
            BasicFileAttributes attributes = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!attributes.isRegularFile() || attributes.size() > MAX_BYTES) return false;
            byte[] bytes = readBounded(file);
            if (bytes.length > MAX_BYTES || bytes.length != attributes.size()) return false;
            return expected.matches(new Identity(attributes, bytes));
        } catch (IOException | RuntimeException failure) {
            return false;
        }
    }

    private static Path inferSlot(Path file) {
        Path parent = file.getParent();
        if (parent != null && parent.getParent() != null && parent.getParent().getFileName() != null
                && "activity-memory".equals(parent.getParent().getFileName().toString())
                && parent.getParent().getParent() != null) return parent.getParent().getParent();
        return parent == null ? file.getRoot() : parent;
    }

    private static boolean safeAncestors(Path path, boolean includeTarget) {
        Path absolute = path.toAbsolutePath().normalize();
        Path current = absolute.getRoot();
        if (current == null) return false;
        int components = absolute.getNameCount() - (includeTarget ? 0 : 1);
        for (int i = 0; i < components; i++) {
            current = current.resolve(absolute.getName(i));
            if (Files.exists(current, LinkOption.NOFOLLOW_LINKS) && Files.isSymbolicLink(current)) return false;
        }
        return true;
    }

    private static byte[] readBounded(Path path) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (InputStream input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) >= 0) {
                if (count == 0) continue;
                if (out.size() + count > MAX_BYTES) return new byte[MAX_BYTES + 1];
                out.write(buffer, 0, count);
            }
        }
        return out.toByteArray();
    }

    private static byte[] encode(Archive archive) {
        validateForWrite(archive.current());
        validateForWrite(archive.previous());
        StringBuilder json = new StringBuilder(512);
        json.append("{\"version\":1,\"current\":");
        appendSnapshot(json, archive.current());
        json.append(",\"previous\":");
        appendSnapshot(json, archive.previous());
        json.append('}');
        return json.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static void validateForWrite(ActivitySnapshot snapshot) {
        if (snapshot == null) return;
        validateSnapshotEvents(snapshot.recent(), snapshot.startedAt(), snapshot.endedAt(), true);
        validateSnapshotEvents(snapshot.totals(), snapshot.startedAt(), snapshot.endedAt(), false);
    }

    private static void appendSnapshot(StringBuilder out, ActivitySnapshot snapshot) {
        if (snapshot == null) { out.append("null"); return; }
        out.append("{\"startedAt\":").append(snapshot.startedAt()).append(",\"endedAt\":").append(snapshot.endedAt())
                .append(",\"recent\":");
        appendEvents(out, snapshot.recent());
        out.append(",\"totals\":");
        appendEvents(out, snapshot.totals());
        out.append(",\"incomplete\":").append(snapshot.incomplete()).append('}');
    }

    private static void appendEvents(StringBuilder out, List<ActivityEvent> events) {
        out.append('[');
        for (int i = 0; i < events.size(); i++) {
            if (i != 0) out.append(',');
            ActivityEvent event = events.get(i);
            out.append("{\"kind\":"); appendString(out, event.kind().name());
            out.append(",\"subject\":"); appendString(out, event.subject());
            out.append(",\"firstAt\":").append(event.firstAt()).append(",\"lastAt\":").append(event.lastAt())
                    .append(",\"amount\":").append(event.amount()).append(",\"occurrences\":").append(event.occurrences())
                    .append(",\"source\":"); appendString(out, event.source().name()); out.append('}');
        }
        out.append(']');
    }

    private static void appendString(StringBuilder out, String value) {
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
                default -> { if (c < 0x20) out.append(String.format("\\u%04X", (int) c)); else out.append(c); }
            }
        }
        out.append('"');
    }

    private static Archive decode(byte[] bytes) throws CharacterCodingException {
        String json = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
        Object parsed = new JsonParser(json).parse();
        Map<String, Object> root = object(parsed, ROOT_FIELDS);
        if (number(root.get("version")) != 1) throw new IllegalArgumentException("Unsupported activity schema version");
        return new Archive(snapshot(root.get("current")), snapshot(root.get("previous")));
    }

    private static ActivitySnapshot snapshot(Object value) {
        if (value == null) return null;
        Map<String, Object> object = object(value, SNAPSHOT_FIELDS);
        long started = number(object.get("startedAt"));
        long ended = number(object.get("endedAt"));
        boolean incomplete = bool(object.get("incomplete"));
        List<ActivityEvent> recent = events(object.get("recent"), 256);
        List<ActivityEvent> totals = events(object.get("totals"), 64);
        validateSnapshotEvents(recent, started, ended, true);
        validateSnapshotEvents(totals, started, ended, false);
        return new ActivitySnapshot(started, ended, recent, totals, incomplete);
    }

    private static void validateSnapshotEvents(List<ActivityEvent> events, long startedAt, long endedAt, boolean recent) {
        Set<String> seen = new java.util.HashSet<>();
        for (ActivityEvent event : events) {
            if (event.firstAt() < startedAt || (endedAt != 0 && event.lastAt() > endedAt))
                throw new IllegalArgumentException("Activity event outside snapshot interval");
            String key = event.kind().name() + '\u0000' + event.source().name() + '\u0000' + event.subject();
            if (recent) key += '\u0000' + Math.floorDiv(event.lastAt(), 60_000L);
            if (!seen.add(key)) throw new IllegalArgumentException("Duplicate aggregate in snapshot list");
        }
    }

    private static List<ActivityEvent> events(Object value, int cap) {
        if (!(value instanceof List<?> list) || list.size() > cap) throw new IllegalArgumentException("Invalid or capped event list");
        List<ActivityEvent> result = new ArrayList<>(list.size());
        for (Object element : list) {
            Map<String, Object> event = object(element, EVENT_FIELDS);
            ActivityEvent.Kind kind = ActivityEvent.Kind.valueOf(string(event.get("kind")));
            String subject = string(event.get("subject"));
            long first = number(event.get("firstAt"));
            long last = number(event.get("lastAt"));
            long amount = number(event.get("amount"));
            long occurrences = number(event.get("occurrences"));
            ActivityEvent.Source source = ActivityEvent.Source.valueOf(string(event.get("source")));
            result.add(new ActivityEvent(kind, subject, first, last, amount, occurrences, source));
        }
        return List.copyOf(result);
    }

    private static Map<String, Object> object(Object value, Set<String> expectedFields) {
        if (!(value instanceof Map<?, ?> raw)) throw new IllegalArgumentException("Expected object");
        if (!raw.keySet().equals(expectedFields)) throw new IllegalArgumentException("Unexpected or missing JSON fields");
        @SuppressWarnings("unchecked") Map<String, Object> typed = (Map<String, Object>) raw;
        return typed;
    }

    private static long number(Object value) {
        if (!(value instanceof Long number)) throw new IllegalArgumentException("Expected integer");
        return number;
    }
    private static boolean bool(Object value) {
        if (!(value instanceof Boolean result)) throw new IllegalArgumentException("Expected boolean");
        return result;
    }
    private static String string(Object value) {
        if (!(value instanceof String text)) throw new IllegalArgumentException("Expected string");
        return text;
    }

    private static byte[] sha256(byte[] bytes) {
        try { return MessageDigest.getInstance("SHA-256").digest(bytes); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
    private static String hex(byte[] bytes) {
        StringBuilder result = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) result.append(String.format("%02x", value & 0xff));
        return result.toString();
    }

    private static final class JsonParser {
        private final String input;
        private int offset;
        JsonParser(String input) { this.input = input; }

        Object parse() {
            skipSpace();
            Object value = value(0);
            skipSpace();
            if (offset != input.length()) fail("Trailing JSON content");
            return value;
        }

        private Object value(int depth) {
            if (depth > 12 || offset >= input.length()) fail("JSON nesting or input limit");
            return switch (input.charAt(offset)) {
                case '{' -> objectValue(depth + 1);
                case '[' -> arrayValue(depth + 1);
                case '"' -> stringValue();
                case 't' -> literal("true", Boolean.TRUE);
                case 'f' -> literal("false", Boolean.FALSE);
                case 'n' -> literal("null", null);
                default -> numberValue();
            };
        }

        private Map<String, Object> objectValue(int depth) {
            offset++;
            skipSpace();
            Map<String, Object> map = new HashMap<>();
            if (take('}')) return map;
            while (true) {
                if (offset >= input.length() || input.charAt(offset) != '"') fail("Object key must be a string");
                String key = stringValue();
                skipSpace(); require(':'); skipSpace();
                Object item = value(depth);
                if (map.containsKey(key)) fail("Duplicate JSON field");
                map.put(key, item);
                skipSpace();
                if (take('}')) return map;
                require(','); skipSpace();
            }
        }

        private List<Object> arrayValue(int depth) {
            offset++;
            skipSpace();
            List<Object> list = new ArrayList<>();
            if (take(']')) return list;
            while (true) {
                if (list.size() >= 257) fail("JSON array exceeds bound");
                list.add(value(depth));
                skipSpace();
                if (take(']')) return list;
                require(','); skipSpace();
            }
        }

        private String stringValue() {
            require('"');
            StringBuilder result = new StringBuilder();
            while (offset < input.length()) {
                char c = input.charAt(offset++);
                if (c == '"') return validateString(result);
                if (c < 0x20) fail("Control in JSON string");
                if (c == '\\') {
                    if (offset >= input.length()) fail("Incomplete JSON escape");
                    char escape = input.charAt(offset++);
                    switch (escape) {
                        case '"', '\\', '/' -> result.append(escape);
                        case 'b' -> result.append('\b');
                        case 'f' -> result.append('\f');
                        case 'n' -> result.append('\n');
                        case 'r' -> result.append('\r');
                        case 't' -> result.append('\t');
                        case 'u' -> result.append(unicodeEscape());
                        default -> fail("Invalid JSON escape");
                    }
                } else result.append(c);
            }
            fail("Unterminated JSON string");
            return "";
        }

        private String validateString(StringBuilder value) {
            for (int i = 0; i < value.length(); i++) {
                char c = value.charAt(i);
                if (Character.isHighSurrogate(c)) {
                    if (i + 1 >= value.length() || !Character.isLowSurrogate(value.charAt(i + 1))) fail("Unpaired Unicode surrogate");
                    i++;
                } else if (Character.isLowSurrogate(c)) fail("Unpaired Unicode surrogate");
            }
            return value.toString();
        }


        private char unicodeEscape() {
            if (offset + 4 > input.length()) fail("Incomplete Unicode escape");
            int value = 0;
            for (int i = 0; i < 4; i++) {
                char hex = input.charAt(offset++);
                int digit = hex >= '0' && hex <= '9' ? hex - '0'
                        : hex >= 'a' && hex <= 'f' ? hex - 'a' + 10
                        : hex >= 'A' && hex <= 'F' ? hex - 'A' + 10 : -1;
                if (digit < 0) fail("Invalid Unicode escape");
                value = (value << 4) | digit;
            }
            return (char) value;
        }

        private Object numberValue() {
            int begin = offset;
            if (take('-') && offset >= input.length()) fail("Invalid JSON number");
            if (take('0')) {
                if (offset < input.length() && Character.isDigit(input.charAt(offset))) fail("Leading zero");
            } else {
                if (offset >= input.length() || input.charAt(offset) < '1' || input.charAt(offset) > '9') fail("Invalid JSON number");
                while (offset < input.length() && input.charAt(offset) >= '0' && input.charAt(offset) <= '9') offset++;
            }
            if (offset < input.length() && ".eE".indexOf(input.charAt(offset)) >= 0) fail("Activity values must be integers");
            try { return Long.parseLong(input.substring(begin, offset)); }
            catch (NumberFormatException overflow) { fail("JSON integer overflow"); return 0L; }
        }

        private Object literal(String text, Object value) {
            if (!input.startsWith(text, offset)) fail("Invalid JSON literal");
            offset += text.length();
            return value;
        }
        private void skipSpace() { while (offset < input.length() && " \t\r\n".indexOf(input.charAt(offset)) >= 0) offset++; }
        private boolean take(char expected) { if (offset < input.length() && input.charAt(offset) == expected) { offset++; return true; } return false; }
        private void require(char expected) { if (!take(expected)) fail("Expected " + expected); }
        private void fail(String message) { throw new IllegalArgumentException(message + " at " + offset); }
    }
}
