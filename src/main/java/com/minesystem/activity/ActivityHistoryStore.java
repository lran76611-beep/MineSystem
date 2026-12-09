package com.minesystem.activity;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Worker-thread-only v2 owner store. A cold gzip segment is forced and atomically installed first;
 * one atomic index replacement then publishes its checksum/identity AND removes represented raw
 * rows. Any failed pre-commit step leaves the previous index/raw archive authoritative.
 */
public final class ActivityHistoryStore {
    public static final long RAW_RETENTION_MILLIS = 10_800_000L;
    public static final long COLD_BUCKET_MILLIS = 300_000L;
    public static final long MAX_COLD_BYTES = 128L * 1024 * 1024;
    public static final int MAX_SEGMENTS = 2_048;
    public static final int MAX_IDENTITIES_PER_BUCKET = 65_536;
    private static final long DEFAULT_COLD_BYTES = MAX_COLD_BYTES;
    private static final int DEFAULT_SEGMENTS = MAX_SEGMENTS;
    private static final long MAX_COLD_IDENTITIES = 1_000_000L;
    private static final int MAX_BUCKET_COMMITS_PER_SAVE = 32;
    private static final int MAX_INDEX_BYTES = 64 * 1024 * 1024;
    private static final int INDEX_MAGIC = 0x41484932; // AHI2
    private static final int INDEX_VERSION = 2;
    private static final String INDEX_NAME = "index.v2";
    private static final String ROOT_NAME = "activity-history-v2";
    private static final String HASH_RE = "[0-9a-f]{64}";

    private final Path ownerDirectory;
    private final Path slot;
    private final UUID player;
    private final String personaHash;
    private final Object slotKey;
    private final long slotCreated;
    private final Path slotRealPath;
    private final long coldByteLimit;
    private final int segmentLimit;
    private List<Segment> segments = List.of();
    private ActivityHistoryArchive archive = ActivityHistoryArchive.empty();
    private FileIdentity expectedIndex;
    private boolean valid;
    private boolean stale;
    private boolean failNextIndexInstall;

    private ActivityHistoryStore(Path directory, long maxColdBytes, int maxSegments) {
        this(directory, maxColdBytes, maxSegments, false);
    }

    private ActivityHistoryStore(Path directory, long maxColdBytes, int maxSegments, boolean failBeforeIndexCommit) {
        failNextIndexInstall = failBeforeIndexCommit;
        ownerDirectory = Objects.requireNonNull(directory, "path").toAbsolutePath().normalize();
        if (maxColdBytes < 1 || maxColdBytes > MAX_COLD_BYTES || maxSegments < 1 || maxSegments > MAX_SEGMENTS)
            throw new IllegalArgumentException("Invalid test/storage capacity");
        coldByteLimit = maxColdBytes; segmentLimit = maxSegments;
        Path playerPath = ownerDirectory.getParent();
        Path root = playerPath == null ? null : playerPath.getParent();
        slot = root == null ? null : root.getParent();
        UUID parsedPlayer = null;
        String parsedHash = null;
        if (playerPath != null && playerPath.getFileName() != null) {
            try { parsedPlayer = UUID.fromString(playerPath.getFileName().toString()); }
            catch (IllegalArgumentException ignored) { }
        }
        if (ownerDirectory.getFileName() != null && ownerDirectory.getFileName().toString().matches(HASH_RE))
            parsedHash = ownerDirectory.getFileName().toString();
        player = parsedPlayer; personaHash = parsedHash;
        Object foundKey = null; long foundCreated = 0; Path foundReal = null;
        boolean safe = slot != null && player != null && personaHash != null && root != null
                && ROOT_NAME.equals(root.getFileName().toString())
                && Files.isDirectory(slot, LinkOption.NOFOLLOW_LINKS) && !Files.isSymbolicLink(slot)
                && safeAncestors(ownerDirectory, false);
        if (safe) {
            try {
                BasicFileAttributes attrs = Files.readAttributes(slot, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                foundKey = attrs.fileKey(); foundCreated = attrs.creationTime().toMillis();
                foundReal = slot.toRealPath(LinkOption.NOFOLLOW_LINKS);
            } catch (IOException | RuntimeException failure) { safe = false; }
        }
        slotKey = foundKey; slotCreated = foundCreated; slotRealPath = foundReal;
        if (!safe) return;
        if (Files.exists(ownerDirectory, LinkOption.NOFOLLOW_LINKS)) {
            if (Files.isSymbolicLink(ownerDirectory) || !Files.isDirectory(ownerDirectory, LinkOption.NOFOLLOW_LINKS)) return;
        }
        Path index = indexPath();
        try {
            if (Files.exists(index, LinkOption.NOFOLLOW_LINKS)) {
                if (Files.isSymbolicLink(index)) return;
                BasicFileAttributes attrs = Files.readAttributes(index, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                if (!attrs.isRegularFile() || attrs.size() > MAX_INDEX_BYTES) return;
                byte[] bytes = readBounded(index, MAX_INDEX_BYTES);
                if (bytes.length != attrs.size()) return;
                DecodedIndex decoded = decodeIndex(bytes);
                if (!decoded.player.equals(player) || !decoded.personaHash.equals(personaHash)
                        || !decoded.slot.matches(capturedSlotIdentity())) return;
                archive = decoded.archive; segments = decoded.segments;
                expectedIndex = new FileIdentity(attrs, bytes);
            }
            if (!verifyDirectoryListing()) return;
            for (Segment segment : segments) decodeVerifiedSummary(segment);
            valid = true;
        } catch (IOException | RuntimeException malformedOrUnsafe) {
            valid = false;
        }
    }

    /** Mechanism-owned v2 owner directory; does not create it. v1 activity-memory remains untouched. */
    public static Path fileFor(Path slot, UUID playerUUID, String persona) {
        Objects.requireNonNull(slot, "slot"); Objects.requireNonNull(playerUUID, "playerUUID");
        Objects.requireNonNull(persona, "persona");
        if (persona.isBlank() || persona.length() > 1_024) throw new IllegalArgumentException("Invalid persona key");
        for (int i = 0; i < persona.length(); i++) {
            char c = persona.charAt(i);
            if (Character.isHighSurrogate(c)) {
                if (i + 1 >= persona.length() || !Character.isLowSurrogate(persona.charAt(++i))) throw new IllegalArgumentException("Invalid persona Unicode");
            } else if (Character.isLowSurrogate(c)) throw new IllegalArgumentException("Invalid persona Unicode");
        }
        String digest = hex(sha256(persona.getBytes(StandardCharsets.UTF_8)));
        return slot.toAbsolutePath().normalize().resolve(ROOT_NAME).resolve(playerUUID.toString()).resolve(digest);
    }

    public static ActivityHistoryStore open(Path path) { return new ActivityHistoryStore(path, DEFAULT_COLD_BYTES, DEFAULT_SEGMENTS); }

    /** Package-private reduced-capacity seam for FIFO tests; never changes production defaults. */
    static ActivityHistoryStore open(Path path, long maxColdBytes, int maxSegments) {
        return new ActivityHistoryStore(path, maxColdBytes, maxSegments);
    }

    /** Package-private deterministic pre-index failure seam; production opens leave it disabled. */
    static ActivityHistoryStore open(Path path, long maxColdBytes, int maxSegments, boolean failBeforeIndexCommit) {
        return new ActivityHistoryStore(path, maxColdBytes, maxSegments, failBeforeIndexCommit);
    }

    public synchronized ActivityHistoryArchive archive() { return archive; }

    public synchronized boolean writable() {
        if (!valid || stale || !slotMatches() || !safeAncestors(ownerDirectory, true)) return false;
        if (!liveIndexMatches() || !verifyDirectoryListing()) { stale = true; return false; }
        return true;
    }

    /**
     * Retains unexpired rows raw, compacts older rows into 5-minute lossy buckets, and publishes the
     * cold index before any compacted row disappears. Failed IO is backpressure, never deletion.
     * A save may publish up to 32 bucket transactions. Success means durable raw/cold state,
     * not completed expiry: remaining expired raw is retried by the next maintenance checkpoint.
     */
    public synchronized boolean save(ActivityHistoryArchive submitted, long now) {
        Objects.requireNonNull(submitted, "archive");
        if (now < 0 || !writable()) return false;
        HashSet<RowId> committedColdIds = new HashSet<>();
        for (Segment segment : segments) committedColdIds.addAll(segment.ids);
        HashSet<RowId> retainedRawIds = new HashSet<>();
        for (ActivityHistoryEntry row : archive.raw()) retainedRawIds.add(new RowId(row.session(), row.sequence()));
        HashSet<RowId> rawUnion = new HashSet<>(retainedRawIds);
        ArrayList<ActivityHistoryEntry> mergeable = new ArrayList<>();
        for (ActivityHistoryEntry row : submitted.raw()) {
            RowId id = new RowId(row.session(), row.sequence());
            // Eviction discards identities as well as statistics. Reject unverifiable old replays
            // rather than resurrecting evicted facts or silently discarding newly supplied rows.
            if (row.recordedAt() < archive.evictedThrough()
                    && !retainedRawIds.contains(id) && !committedColdIds.contains(id)) return false;
            if (committedColdIds.contains(id)) continue;
            rawUnion.add(id);
            if (rawUnion.size() > ActivityHistoryArchive.MAX_RAW_ROWS) return false;
            mergeable.add(row);
        }
        ActivityHistory merged = new ActivityHistory(archive);
        merged.merge(new ActivityHistoryArchive(mergeable, submitted.incomplete(), submitted.evictedThrough()));
        ActivityHistoryArchive input = merged.snapshot();
        long cutoff = now <= RAW_RETENTION_MILLIS ? 0 : now - RAW_RETENTION_MILLIS;
        TreeMap<Long, List<ActivityHistoryEntry>> additionsByBucket = new TreeMap<>();
        boolean blocked = false;
        for (ActivityHistoryEntry row : input.raw()) {
            if (row.recordedAt() >= cutoff) continue;
            RowId id = new RowId(row.session(), row.sequence());
            if (row.recordedAt() < input.evictedThrough()) { blocked = true; continue; }
            if (!committedColdIds.contains(id))
                additionsByBucket.computeIfAbsent(bucketStart(row.recordedAt()), ignored -> new ArrayList<>()).add(row);
        }

        int committedBuckets = 0;
        for (Map.Entry<Long, List<ActivityHistoryEntry>> group : additionsByBucket.entrySet()) {
            if (committedBuckets >= MAX_BUCKET_COMMITS_PER_SAVE) { blocked = true; break; }
            long start = group.getKey(), end = bucketEnd(start);
            List<Segment> before = segments;
            Segment prior = findSegment(before, start);
            HashSet<RowId> ids = new HashSet<>(prior == null ? List.of() : prior.ids);
            ArrayList<ActivityHistoryEntry> fresh = new ArrayList<>();
            for (ActivityHistoryEntry row : group.getValue()) {
                RowId id = new RowId(row.session(), row.sequence());
                if (ids.add(id)) fresh.add(row);
            }
            if (ids.size() > MAX_IDENTITIES_PER_BUCKET) { blocked = true; continue; }

            ActivityIntervalSummary summary;
            try {
                ActivityHistory contribution = new ActivityHistory(ActivityHistoryArchive.empty());
                for (ActivityHistoryEntry row : fresh) contribution.append(row);
                summary = contribution.query(start, end);
                if (prior != null) summary = decodeVerifiedSummary(prior).combineSameBucket(summary);
            } catch (IOException | RuntimeException badCold) {
                stale = true;
                return false;
            }
            byte[] compressed;
            try { compressed = ActivityHistoryCodec.gzipSummary(summary); }
            catch (RuntimeException tooLarge) { blocked = true; continue; }
            byte[] digest = sha256(compressed);
            Segment replacement = new Segment(start, end, "c-" + start + "-" + hex(digest) + ".gz",
                    compressed.length, digest, sortedIds(ids));

            ArrayList<Segment> proposed = new ArrayList<>();
            for (Segment segment : before) if (segment.from != start) proposed.add(segment);
            proposed.add(replacement);
            proposed.sort(Comparator.comparingLong(Segment::from));
            ArrayList<Segment> evicted = new ArrayList<>();
            long nextEvictedThrough = Math.max(archive.evictedThrough(), input.evictedThrough());
            long coldBytes = sumBytes(proposed);
            long identityCount = totalIdentities(proposed);
            while (proposed.size() > segmentLimit || coldBytes > coldByteLimit || identityCount > MAX_COLD_IDENTITIES) {
                if (proposed.isEmpty()) break;
                Segment oldest = proposed.remove(0);
                coldBytes -= oldest.size;
                identityCount -= oldest.ids.size();
                evicted.add(oldest);
                nextEvictedThrough = Math.max(nextEvictedThrough, oldest.to);
            }
            if (proposed.stream().noneMatch(segment -> segment.from == start && segment.name.equals(replacement.name))) {
                // Keep this bucket raw if no bounded index state can commit its cold summary.
                blocked = true;
                continue;
            }
            if (prior != null && !prior.name.equals(replacement.name)) evicted.add(prior);

            boolean installed = false;
            try {
                if (prior == null || !prior.name.equals(replacement.name)) {
                    installCold(replacement.name, compressed);
                    installed = true;
                }
                HashSet<RowId> newlyCold = new HashSet<>();
                for (ActivityHistoryEntry row : fresh) newlyCold.add(new RowId(row.session(), row.sequence()));
                committedColdIds.addAll(newlyCold);
                ActivityHistoryArchive nextArchive = archiveFor(input, cutoff, proposed, committedColdIds,
                        input.incomplete() || blocked || nextEvictedThrough > input.evictedThrough(),
                        Math.max(input.evictedThrough(), nextEvictedThrough));
                if (!commitIndex(nextArchive, proposed)) return false;
                committedBuckets++;
            } catch (IOException | RuntimeException failedBeforeIndex) {
                // A cold file installed without an index is an orphan; preserve it and stop writes.
                if (installed) stale = true;
                return false;
            }
            if (!deleteUnindexedSegments(evicted)) return false;
        }

        ArrayList<Segment> current = new ArrayList<>(segments);
        ActivityHistoryArchive finalArchive = archiveFor(input, cutoff, current, committedColdIds,
                input.incomplete() || blocked || archive.evictedThrough() > input.evictedThrough(),
                Math.max(input.evictedThrough(), archive.evictedThrough()));
        if (!finalArchive.equals(archive)) {
            try {
                if (!commitIndex(finalArchive, current)) return false;
            } catch (IOException | RuntimeException failedIndex) {
                return false;
            }
        }
        // Every submitted row is now durably raw, indexed cold, or explicitly FIFO-evicted.
        // A work/capacity bound must not turn an acknowledged checkpoint into a failed replay.
        return !stale;
    }

    private ActivityHistoryArchive archiveFor(ActivityHistoryArchive input, long cutoff, List<Segment> indexed,
                                                Set<RowId> committedIds, boolean incomplete, long evictedThrough) {
        TreeMap<Long, Segment> byStart = new TreeMap<>();
        for (Segment segment : indexed) byStart.put(segment.from, segment);
        ArrayList<ActivityHistoryEntry> retained = new ArrayList<>();
        for (ActivityHistoryEntry row : input.raw()) {
            if (row.recordedAt() >= cutoff) { retained.add(row); continue; }
            RowId id = new RowId(row.session(), row.sequence());
            Segment bucket = byStart.get(bucketStart(row.recordedAt()));
            boolean retainedCold = bucket != null && bucket.contains(id);
            boolean explicitlyEvicted = committedIds.contains(id) && row.recordedAt() < evictedThrough;
            if (!retainedCold && !explicitlyEvicted) retained.add(row);
        }
        return new ActivityHistoryArchive(retained, incomplete, evictedThrough);
    }

    private boolean commitIndex(ActivityHistoryArchive nextArchive, List<Segment> nextSegments) throws IOException {
        DecodedIndex next = new DecodedIndex(player, personaHash, capturedSlotIdentity(), nextArchive, List.copyOf(nextSegments));
        byte[] bytes = encodeIndex(next);
        if (bytes.length > MAX_INDEX_BYTES) throw new IOException("Activity index exceeds bound");
        if (!slotMatches() || !safeAncestors(ownerDirectory, true) || !liveIndexMatches())
            throw new IOException("Owner/index identity changed");
        installIndex(bytes);
        archive = nextArchive;
        segments = List.copyOf(nextSegments);
        try {
            BasicFileAttributes attrs = Files.readAttributes(indexPath(), BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            expectedIndex = new FileIdentity(attrs, bytes);
            valid = true;
            return true;
        } catch (IOException | RuntimeException identityReadFailure) {
            stale = true;
            return false;
        }
    }

    private boolean deleteUnindexedSegments(List<Segment> removed) {
        for (Segment old : removed) {
            if (segments.stream().anyMatch(segment -> segment.name.equals(old.name))) continue;
            try {
                Path file = ownerDirectory.resolve(old.name);
                if (!safeRegularFile(file) || !MessageDigest.isEqual(old.hash,
                        sha256(readBounded(file, ActivityHistoryCodec.MAX_COMPRESSED_SUMMARY_BYTES)))) {
                    stale = true;
                    return false;
                }
                Files.delete(file);
            } catch (IOException | RuntimeException changedOrMissing) {
                stale = true;
                return false;
            }
        }
        if (!verifyDirectoryListing()) { stale = true; return false; }
        return true;
    }

    private static long totalIdentities(List<Segment> segments) {
        long count = 0;
        for (Segment segment : segments) count += segment.ids.size();
        return count;
    }

    public synchronized ActivityIntervalSummary query(long fromInclusive, long toExclusive) {
        if (fromInclusive < 0 || toExclusive < fromInclusive) throw new IllegalArgumentException("Invalid query interval");
        ActivityIntervalSummary raw = new ActivityHistory(archive).query(fromInclusive, toExclusive);
        ActivityIntervalSummary.Builder combined = new ActivityIntervalSummary.Builder(fromInclusive, toExclusive);
        combined.mergeStatistics(raw);
        for (Segment segment : segments) {
            if (segment.to <= fromInclusive || segment.from >= toExclusive) continue;
            try {
                ActivityIntervalSummary cold = decodeVerifiedSummary(segment);
                combined.mergeStatistics(cold);
                if (fromInclusive > segment.from || toExclusive < segment.to) combined.boundaryUncertain = true;
            } catch (IOException | RuntimeException corrupt) {
                stale = true; combined.incomplete = true; combined.boundaryUncertain = true;
            }
        }
        if (archive.evictedThrough() > 0) combined.incomplete = true;
        return combined.build();
    }


    private void installCold(String name, byte[] bytes) throws IOException {
        Path destination = ownerDirectory.resolve(name);
        if (Files.exists(destination, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Cold destination already exists");
        writeAtomic(destination, bytes, false);
    }

    private void installIndex(byte[] bytes) throws IOException {
        if (failNextIndexInstall) {
            failNextIndexInstall = false;
            throw new IOException("Injected pre-index failure");
        }
        writeAtomic(indexPath(), bytes, true);
    }

    private void writeAtomic(Path destination, byte[] bytes, boolean replace) throws IOException {
        if (!slotMatches()) throw new IOException("Slot identity changed");
        ensureOwnerDirectories();
        Path parent = destination.getParent();
        Path temporary = Files.createTempFile(parent, ".activity-v2-", ".tmp");
        boolean moved = false;
        try {
            try (FileChannel channel = FileChannel.open(temporary, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING, LinkOption.NOFOLLOW_LINKS)) {
                ByteBuffer buffer = ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) channel.write(buffer);
                channel.force(true);
            }
            if (!slotMatches() || !safeAncestors(ownerDirectory, true)) throw new IOException("Owner path changed");
            if (replace) Files.move(temporary, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            else Files.move(temporary, destination, StandardCopyOption.ATOMIC_MOVE);
            moved = true;
        } catch (AtomicMoveNotSupportedException unsupported) {
            throw new IOException("Atomic replacement is required", unsupported);
        } finally {
            if (!moved) try { Files.deleteIfExists(temporary); } catch (IOException ignored) { stale = true; }
        }
    }

    private void ensureOwnerDirectories() throws IOException {
        if (!slotMatches() || !safeAncestors(ownerDirectory, false)) throw new IOException("Unsafe owner path");
        Path current = slot;
        for (Path component : slot.relativize(ownerDirectory)) {
            current = current.resolve(component);
            if (Files.exists(current, LinkOption.NOFOLLOW_LINKS)) {
                if (Files.isSymbolicLink(current) || !Files.isDirectory(current, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Unsafe owner directory");
            } else Files.createDirectory(current);
        }
        if (!slotMatches()) throw new IOException("Slot replaced during directory creation");
    }

    private byte[] readVerified(Segment segment) throws IOException {
        Path file = ownerDirectory.resolve(segment.name);
        if (!safeRegularFile(file) || Files.size(file) != segment.size) throw new IOException("Cold segment identity mismatch");
        byte[] bytes = readBounded(file, ActivityHistoryCodec.MAX_COMPRESSED_SUMMARY_BYTES);
        if (bytes.length != segment.size || !MessageDigest.isEqual(segment.hash, sha256(bytes))) throw new IOException("Cold segment hash mismatch");
        return bytes;
    }

    private ActivityIntervalSummary decodeVerifiedSummary(Segment segment) throws IOException {
        ActivityIntervalSummary summary = ActivityHistoryCodec.gunzipSummary(readVerified(segment));
        if (summary.fromInclusive() != segment.from || summary.toExclusive() != segment.to)
            throw new IOException("Cold summary interval mismatch");
        return summary;
    }

    private boolean liveIndexMatches() {
        try {
            Path index = indexPath();
            if (!Files.exists(index, LinkOption.NOFOLLOW_LINKS)) return expectedIndex == null;
            if (expectedIndex == null || Files.isSymbolicLink(index)) return false;
            BasicFileAttributes attrs = Files.readAttributes(index, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!attrs.isRegularFile() || attrs.size() > MAX_INDEX_BYTES) return false;
            byte[] bytes = readBounded(index, MAX_INDEX_BYTES);
            return bytes.length == attrs.size() && expectedIndex.matches(new FileIdentity(attrs, bytes));
        } catch (IOException | RuntimeException failure) { return false; }
    }

    private boolean verifyDirectoryListing() {
        try {
            if (!Files.exists(ownerDirectory, LinkOption.NOFOLLOW_LINKS)) return expectedIndex == null && segments.isEmpty();
            if (Files.isSymbolicLink(ownerDirectory) || !Files.isDirectory(ownerDirectory, LinkOption.NOFOLLOW_LINKS)) return false;
            HashSet<String> expected = new HashSet<>();
            if (expectedIndex != null) expected.add(INDEX_NAME);
            for (Segment segment : segments) expected.add(segment.name);
            int seen = 0;
            try (DirectoryStream<Path> files = Files.newDirectoryStream(ownerDirectory)) {
                for (Path file : files) {
                    if (++seen > MAX_SEGMENTS + 2 || Files.isSymbolicLink(file)) return false;
                    String name = file.getFileName().toString();
                    if (!expected.remove(name)) return false;
                    if (INDEX_NAME.equals(name)) {
                        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return false;
                    } else if (!safeRegularFile(file)) return false;
                }
            }
            return expected.isEmpty();
        } catch (IOException | RuntimeException failure) { return false; }
    }

    private boolean safeRegularFile(Path file) {
        return !Files.isSymbolicLink(file) && Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS);
    }

    private boolean slotMatches() {
        if (slot == null || slotRealPath == null || Files.isSymbolicLink(slot) || !Files.isDirectory(slot, LinkOption.NOFOLLOW_LINKS)) return false;
        try {
            BasicFileAttributes attrs = Files.readAttributes(slot, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            Path real = slot.toRealPath(LinkOption.NOFOLLOW_LINKS);
            if (slotKey != null) return slotKey.equals(attrs.fileKey()) && slotRealPath.equals(real);
            return slotCreated == attrs.creationTime().toMillis() && slotRealPath.equals(real);
        } catch (IOException | RuntimeException failure) { return false; }
    }

    private SlotIdentity capturedSlotIdentity() { return new SlotIdentity(slotRealPath.toString(), slotCreated, slotKey == null ? "" : slotKey.toString()); }

    private Path indexPath() { return ownerDirectory.resolve(INDEX_NAME); }

    private static boolean safeAncestors(Path path, boolean includeTarget) {
        Path absolute = path.toAbsolutePath().normalize(); Path root = absolute.getRoot();
        if (root == null) return false;
        Path current = root;
        int count = absolute.getNameCount() - (includeTarget ? 0 : 1);
        for (int i = 0; i < count; i++) {
            current = current.resolve(absolute.getName(i));
            if (Files.exists(current, LinkOption.NOFOLLOW_LINKS) && Files.isSymbolicLink(current)) return false;
        }
        return true;
    }

    private static byte[] readBounded(Path path, int max) throws IOException {
        if (Files.isSymbolicLink(path)) throw new IOException("Symbolic link refused");
        try (var input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192]; int n;
            while ((n = input.read(buffer)) != -1) {
                if (out.size() + n > max) throw new IOException("File exceeds bound");
                out.write(buffer, 0, n);
            }
            return out.toByteArray();
        }
    }

    private static long bucketStart(long time) { return Math.floorDiv(time, COLD_BUCKET_MILLIS) * COLD_BUCKET_MILLIS; }
    private static long bucketEnd(long start) { return start > Long.MAX_VALUE - COLD_BUCKET_MILLIS ? Long.MAX_VALUE : start + COLD_BUCKET_MILLIS; }
    private static long sumBytes(List<Segment> segments) { long sum = 0; for (Segment s : segments) sum = Math.addExact(sum, s.size); return sum; }
    private static Segment findSegment(List<Segment> segments, long start) {
        int low = 0, high = segments.size() - 1;
        while (low <= high) {
            int mid = (low + high) >>> 1;
            Segment candidate = segments.get(mid);
            if (candidate.from < start) low = mid + 1;
            else if (candidate.from > start) high = mid - 1;
            else return candidate;
        }
        return null;
    }
    private static Segment findByName(List<Segment> segments, String name) { for (Segment s : segments) if (s.name.equals(name)) return s; return null; }
    private static boolean containsId(List<ActivityHistoryEntry> rows, RowId id) {
        for (ActivityHistoryEntry row : rows) if (row.session().equals(id.session) && row.sequence() == id.sequence) return true;
        return false;
    }
    private static List<RowId> sortedIds(Set<RowId> ids) {
        ArrayList<RowId> sorted = new ArrayList<>(ids);
        sorted.sort(Comparator.comparing((RowId id) -> id.session.toString()).thenComparingLong(id -> id.sequence));
        return List.copyOf(sorted);
    }
    private static int compareRowIds(RowId left, RowId right) {
        int comparison = left.session.toString().compareTo(right.session.toString());
        return comparison != 0 ? comparison : Long.compare(left.sequence, right.sequence);
    }

    private static byte[] encodeIndex(DecodedIndex index) {
        try {
            byte[] raw = ActivityHistoryCodec.encodeArchive(index.archive);
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (DataOutputStream out = new DataOutputStream(bytes)) {
                out.writeInt(INDEX_MAGIC); out.writeInt(INDEX_VERSION); writeString(out, index.player.toString(), 36);
                writeString(out, index.personaHash, 64); writeString(out, index.slot.realPath, 2_048);
                out.writeLong(index.slot.creationTime); writeString(out, index.slot.fileKey, 512);
                out.writeInt(raw.length); out.write(raw); out.writeInt(index.segments.size());
                for (Segment segment : index.segments) {
                    out.writeLong(segment.from); out.writeLong(segment.to); writeString(out, segment.name, 192);
                    out.writeLong(segment.size); out.write(segment.hash); out.writeInt(segment.ids.size());
                    for (RowId id : segment.ids) { out.writeLong(id.session.getMostSignificantBits()); out.writeLong(id.session.getLeastSignificantBits()); out.writeLong(id.sequence); }
                }
            }
            if (bytes.size() > MAX_INDEX_BYTES) throw new IllegalArgumentException("Index exceeds byte bound");
            return bytes.toByteArray();
        } catch (IOException impossible) { throw new IllegalStateException("Index encoding failed", impossible); }
    }

    private static DecodedIndex decodeIndex(byte[] bytes) throws IOException {
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes))) {
            if (in.readInt() != INDEX_MAGIC || in.readInt() != INDEX_VERSION) throw new IllegalArgumentException("Unknown activity index version");
            UUID player = UUID.fromString(readString(in, 36)); String personaHash = readString(in, 64);
            if (!personaHash.matches(HASH_RE)) throw new IllegalArgumentException("Invalid owner persona hash");
            SlotIdentity slot = new SlotIdentity(readString(in, 2_048), in.readLong(), readString(in, 512));
            if (slot.creationTime < 0) throw new IllegalArgumentException("Invalid slot identity");
            int rawSize = bounded(in.readInt(), ActivityHistoryCodec.MAX_ARCHIVE_BYTES);
            byte[] raw = in.readNBytes(rawSize); if (raw.length != rawSize) throw new IOException("Truncated raw archive");
            ActivityHistoryArchive archive = ActivityHistoryCodec.decodeArchive(raw);
            int count = bounded(in.readInt(), MAX_SEGMENTS);
            ArrayList<Segment> segments = new ArrayList<>(count); HashSet<String> names = new HashSet<>();
            HashSet<Long> bucketStarts = new HashSet<>(); long totalCold = 0;
            long totalColdIdentityCount = 0;
            HashSet<RowId> allColdIds = new HashSet<>();
            HashSet<RowId> rawIds = new HashSet<>();
            for (ActivityHistoryEntry row : archive.raw()) rawIds.add(new RowId(row.session(), row.sequence()));
            for (int i = 0; i < count; i++) {
                long from = in.readLong(), to = in.readLong(); String name = readString(in, 192); long size = in.readLong();
                byte[] hash = in.readNBytes(32); if (hash.length != 32) throw new IOException("Truncated hash");
                int idsCount = bounded(in.readInt(), MAX_IDENTITIES_PER_BUCKET);
                totalColdIdentityCount += idsCount;
                if (totalColdIdentityCount > MAX_COLD_IDENTITIES) throw new IllegalArgumentException("Cold identity index exceeds bound");
                ArrayList<RowId> ids = new ArrayList<>(idsCount); HashSet<RowId> unique = new HashSet<>();
                for (int j = 0; j < idsCount; j++) {
                    RowId id = new RowId(new UUID(in.readLong(), in.readLong()), in.readLong());
                    if (!unique.add(id) || !allColdIds.add(id) || rawIds.contains(id))
                        throw new IllegalArgumentException("Invalid/duplicate cold identity");
                    ids.add(id);
                }
                if (from < 0 || to <= from || from % COLD_BUCKET_MILLIS != 0 || to != bucketEnd(from)
                        || size < 1 || size > ActivityHistoryCodec.MAX_COMPRESSED_SUMMARY_BYTES
                        || !name.matches("c-[0-9]+-[0-9a-f]{64}\\.gz") || !name.equals("c-" + from + "-" + hex(hash) + ".gz")
                        || !names.add(name) || !bucketStarts.add(from)) throw new IllegalArgumentException("Invalid cold index entry");
                totalCold = Math.addExact(totalCold, size); if (totalCold > MAX_COLD_BYTES) throw new IllegalArgumentException("Cold quota exceeded");
                ids.sort(Comparator.comparing((RowId id) -> id.session.toString()).thenComparingLong(id -> id.sequence));
                segments.add(new Segment(from, to, name, size, hash, List.copyOf(ids)));
            }
            if (in.read() != -1) throw new IllegalArgumentException("Trailing index data");
            segments.sort(Comparator.comparingLong(Segment::from));
            return new DecodedIndex(player, personaHash, slot, archive, List.copyOf(segments));
        }
    }

    private static void writeString(DataOutputStream out, String value, int max) throws IOException {
        if (value == null || value.length() > max) throw new IllegalArgumentException("Index string exceeds bound");
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8); if (bytes.length > max * 4) throw new IllegalArgumentException("Index string exceeds byte bound");
        out.writeInt(bytes.length); out.write(bytes);
    }
    private static String readString(DataInputStream in, int max) throws IOException {
        int n = in.readInt(); if (n < 0 || n > max * 4) throw new IllegalArgumentException("Index string exceeds bound");
        byte[] bytes = in.readNBytes(n); if (bytes.length != n) throw new IOException("Truncated index string");
        String value = new String(bytes, StandardCharsets.UTF_8);
        if (value.length() > max || !Arrays.equals(value.getBytes(StandardCharsets.UTF_8), bytes)) throw new IllegalArgumentException("Invalid index UTF-8");
        return value;
    }
    private static int bounded(int value, int max) { if (value < 0 || value > max) throw new IllegalArgumentException("Index bound exceeded"); return value; }
    private static byte[] sha256(byte[] bytes) {
        try { return MessageDigest.getInstance("SHA-256").digest(bytes); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
    private static String hex(byte[] bytes) { StringBuilder out = new StringBuilder(bytes.length * 2); for (byte b : bytes) out.append(String.format("%02x", b & 0xff)); return out.toString(); }

    private record RowId(UUID session, long sequence) { RowId { Objects.requireNonNull(session); if (sequence < 1) throw new IllegalArgumentException("Invalid row ID"); } }
    private record Segment(long from, long to, String name, long size, byte[] hash, List<RowId> ids) {
        Segment { hash = hash.clone(); ids = List.copyOf(ids); }
        boolean contains(RowId id) {
            int low = 0, high = ids.size() - 1;
            while (low <= high) {
                int mid = (low + high) >>> 1;
                int comparison = compareRowIds(ids.get(mid), id);
                if (comparison < 0) low = mid + 1;
                else if (comparison > 0) high = mid - 1;
                else return true;
            }
            return false;
        }
    }
    private record PendingSegment(Segment segment, byte[] bytes, Set<RowId> newIds) { }
    private record SlotIdentity(String realPath, long creationTime, String fileKey) {
        SlotIdentity { Objects.requireNonNull(realPath); Objects.requireNonNull(fileKey); }
        boolean matches(SlotIdentity other) {
            return other != null && realPath.equals(other.realPath) && creationTime == other.creationTime
                    && (fileKey.isEmpty() || other.fileKey.isEmpty() || fileKey.equals(other.fileKey));
        }
    }
    private record DecodedIndex(UUID player, String personaHash, SlotIdentity slot, ActivityHistoryArchive archive, List<Segment> segments) { }
    private static final class FileIdentity {
        final Object key; final long size; final long modified; final byte[] hash;
        FileIdentity(BasicFileAttributes attrs, byte[] bytes) { key = attrs.fileKey(); size = attrs.size(); modified = attrs.lastModifiedTime().toMillis(); hash = sha256(bytes); }
        boolean matches(FileIdentity other) { return other != null && Objects.equals(key, other.key) && size == other.size && modified == other.modified && MessageDigest.isEqual(hash, other.hash); }
    }
}
