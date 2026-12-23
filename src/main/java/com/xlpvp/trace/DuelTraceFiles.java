package com.xlpvp.trace;

import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermissions;
import java.text.Normalizer;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

final class DuelTraceFiles {
    private static final int RETAIN = 100;
    private static final long SERVER_BYTES = 200L * 1024 * 1024;
    private static final int FIELD_BYTES = 48;
    private static final int MAX_HEADER_BYTES = 8192;
    private static final int MAX_ACK_PREFIX_BYTES = 65536;
    private static final String UUID_PATTERN = "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}";
    private static final Pattern UUID_TEXT = Pattern.compile(UUID_PATTERN);
    private static final String DATE_PATTERN = "[0-9]{4}-[0-9]{2}-[0-9]{2}";
    private static final String TIME_PATTERN = "[0-9]{2}-[0-9]{2}-[0-9]{2}";
    private static final Pattern NAMED = Pattern.compile(DATE_PATTERN + "_" + TIME_PATTERN
            + "_.+_(Клиент|Сервер)_(" + UUID_PATTERN + ")\\.jsonl");
    private static final Pattern OLD_SERVER = Pattern.compile(DATE_PATTERN + "T" + TIME_PATTERN
            + "(?:\\.[0-9]{1,9})?Z_(" + UUID_PATTERN + ")_[0-9]{1,20}\\.jsonl");
    private static final Pattern OLD_CLIENT = Pattern.compile("client-(" + UUID_PATTERN + ")-[0-9]{1,20}\\.jsonl");
    private static final Pattern CONTROL_CHARACTERS = Pattern.compile("[\\p{C}\\p{Zl}\\p{Zp}]");
    private static final DateTimeFormatter FILE_TIME = DateTimeFormatter.ofPattern("uuuu-MM-dd_HH-mm-ss", Locale.ROOT)
            .withZone(ZoneOffset.UTC);
    private static final DateTimeFormatter LIST_TIME = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss", Locale.ROOT)
            .withZone(ZoneOffset.UTC);
    private static final Comparator<Entry> NEWEST_FIRST = Comparator.comparing(Entry::time).reversed()
            .thenComparing(entry -> entry.path().getFileName().toString());
    private static final System.Logger LOGGER = System.getLogger(DuelTraceFiles.class.getName());
    private static final Object FILE_MUTATION = new Object();
    private static final Object ROTATION = new Object();
    private static final Map<Path, Active> ACTIVE = new ConcurrentHashMap<>();
    // Guarded by ROTATION. Only the server writer tracks growth between full scans.
    private static Path serverDirectory;
    private static long remainingBytes;

    private DuelTraceFiles() {}

    static Path create(Path dir, boolean client, Instant time, String first, String second, String kit, UUID trace) throws IOException {
        Path directory = Files.createDirectories(dir).toRealPath();
        String side = client ? "Клиент" : "Сервер";
        String name = FILE_TIME.format(time) + "_" + filenameField(first) + "_" + filenameField(second)
                + "_" + filenameField(kit) + "_" + side + "_" + trace + ".jsonl";
        Path file = directory.resolve(name);
        Entry entry = new Entry(file, client, time, label(first), label(second), label(kit), trace);
        synchronized (FILE_MUTATION) {
            if (ACTIVE.containsKey(file)) throw new FileAlreadyExistsException(file.toString());
            if (directory.getFileSystem().supportedFileAttributeViews().contains("posix")) {
                Files.createFile(file, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
            } else {
                Files.createFile(file);
            }
            ACTIVE.put(file, new Active(entry));
        }
        return file;
    }

    static void closed(Path file) {
        Path path = file.toAbsolutePath().normalize();
        try {
            Active recording;
            synchronized (FILE_MUTATION) {
                recording = ACTIVE.remove(path);
                if (recording == null) return;
                if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)
                        && Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS).size() == 0) {
                    Files.deleteIfExists(path);
                    return;
                }
            }
            synchronized (ROTATION) {
                if (recording.entry.client()) prune(path.getParent());
                else pruneServer(path.getParent());
            }
        } catch (IOException e) {
            LOGGER.log(System.Logger.Level.WARNING, "Could not clean up duel trace files in " + path.getParent(), e);
        }
    }

    static void serverStarted(Path directory) {
        try {
            if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) return;
            synchronized (ROTATION) {
                pruneServer(directory.toRealPath());
            }
        } catch (IOException e) {
            LOGGER.log(System.Logger.Level.WARNING, "Could not rotate server duel traces at startup", e);
        }
    }

    // Called on the writer after flushing, never on the tick thread. Usually just one stat.
    static void serverFlushed(Path file) {
        try {
            synchronized (ROTATION) {
                Active recording = ACTIVE.get(file);
                if (recording == null || recording.entry.client()) return;
                if (!file.getParent().equals(serverDirectory)) {
                    pruneServer(file.getParent());
                    return;
                }
                // Active files alone exceed the limit. The next close will rescan.
                if (remainingBytes < 0) return;
                long bytes = size(file);
                remainingBytes -= bytes - recording.countedBytes;
                recording.countedBytes = bytes;
                if (remainingBytes < 0) pruneServer(serverDirectory);
            }
        } catch (IOException e) {
            LOGGER.log(System.Logger.Level.WARNING, "Could not check server duel trace size", e);
        }
    }

    private static long size(Path file) throws IOException {
        return Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS).size();
    }

    static void clientReady(Path serverFile) {
        Active active = ACTIVE.get(serverFile.toAbsolutePath().normalize());
        if (active != null && !active.entry.client()) active.clientReady = true;
    }

    static List<String> list(Path dir) {
        try {
            List<Entry> entries = entries(dir, false);
            List<String> result = new ArrayList<>(Math.min(entries.size(), RETAIN));
            for (Entry entry : entries) {
                Active active = ACTIVE.get(entry.path());
                boolean ready = (active != null && active.clientReady) || hasClientReadyEvent(entry);
                result.add(LIST_TIME.format(entry.time()) + " · " + entry.first() + " vs " + entry.second()
                        + " · " + entry.kit() + " · Сервер" + (ready ? " · Клиент" : "")
                        + " · " + entry.trace().toString().substring(0, 8));
                if (result.size() == RETAIN) break;
            }
            return List.copyOf(result);
        } catch (IOException e) {
            LOGGER.log(System.Logger.Level.WARNING, "Could not list duel trace files in " + dir, e);
            return List.of();
        }
    }

    private static void pruneServer(Path dir) throws IOException {
        List<Entry> records = entries(dir, false);
        int count = records.size();
        long free = SERVER_BYTES;
        for (Entry record : records) {
            long bytes = size(record.path());
            free -= bytes;
            Active recording = ACTIVE.get(record.path());
            if (recording != null) recording.countedBytes = bytes;
        }
        for (Entry record : records.reversed()) {
            if (count <= RETAIN && free >= 0) break;
            Path path = record.path();
            if (ACTIVE.containsKey(path)) continue;
            // The writer may have closed while entries() was scanning. Check the header on disk.
            if (!record.equals(readEntry(path, parseName(path.getFileName().toString())))) continue;
            synchronized (FILE_MUTATION) {
                if (ACTIVE.containsKey(path) || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) continue;
                long bytes = size(path);
                if (Files.deleteIfExists(path)) {
                    free += bytes;
                    count--;
                }
            }
        }
        serverDirectory = dir;
        remainingBytes = free;
    }

    private static void prune(Path dir) throws IOException {
        Set<Path> open = Set.copyOf(ACTIVE.keySet());
        List<Entry> entries = entries(dir, true);
        int server = 0, client = 0;
        for (Entry entry : entries) {
            if (!open.contains(entry.path())) continue;
            if (entry.client()) client++;
            else server++;
        }
        for (Entry entry : entries) {
            Path path = entry.path();
            if (open.contains(path)) continue;
            if ((entry.client() ? ++client : ++server) <= RETAIN) continue;
            synchronized (FILE_MUTATION) {
                if (!ACTIVE.containsKey(path) && Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
                    Files.deleteIfExists(path);
                }
            }
        }
    }

    private static List<Entry> entries(Path dir, boolean includeClient) throws IOException {
        if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) return List.of();
        List<Entry> result = new ArrayList<>();
        try (var files = Files.newDirectoryStream(dir.toRealPath(), "*.jsonl")) {
            for (Path path : files) {
                Name name = parseName(path.getFileName().toString());
                if (name == null || (name.client() && !includeClient) || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
                    continue;
                }
                Active active = ACTIVE.get(path);
                Entry entry = active == null ? readEntry(path, name) : active.entry;
                if (entry != null) result.add(entry);
            }
        }
        result.sort(NEWEST_FIRST);
        return result;
    }

    private static Name parseName(String name) {
        var named = NAMED.matcher(name);
        if (named.matches()) return new Name(named.group(1).equals("Клиент"), false, named.group(2));
        var server = OLD_SERVER.matcher(name);
        if (server.matches()) return new Name(false, true, server.group(1));
        var client = OLD_CLIENT.matcher(name);
        if (client.matches()) return new Name(true, true, client.group(1));
        return null;
    }

    private static Entry readEntry(Path path, Name name) {
        String prefix;
        try (var stream = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
            prefix = new String(stream.readNBytes(MAX_HEADER_BYTES), StandardCharsets.UTF_8);
        } catch (IOException ignored) {
            // A concurrent rotation can remove a directory entry before it is opened.
            return null;
        }
        int newline = prefix.indexOf('\n');
        if (newline < 0) return null;
        JsonObject header = parseObject(prefix.substring(0, newline));
        if (header == null || !"start".equals(string(header, "event")) || number(header, "format", -1) != 1) return null;
        String duel = string(header, "duel");
        String trace = string(header, "trace");
        if (!UUID_TEXT.matcher(duel).matches()) return null;
        String expected = name.legacy() && !name.client() ? duel : trace;
        if (!name.id().equals(expected)) return null;

        Instant time;
        try {
            time = Instant.parse(string(header, "utc"));
        } catch (DateTimeParseException ignored) {
            return null;
        }
        if (name.client()) {
            if (!UUID_TEXT.matcher(string(header, "actor")).matches()
                    || !UUID_TEXT.matcher(string(header, "opponent")).matches()) return null;
            return new Entry(path, true, time, "", "", "", UUID.fromString(trace));
        }

        var players = header.get("players");
        if (players == null || !players.isJsonArray() || players.getAsJsonArray().size() != 2) return null;
        var first = players.getAsJsonArray().get(0);
        var second = players.getAsJsonArray().get(1);
        if (!first.isJsonObject() || !second.isJsonObject()) return null;
        JsonObject a = first.getAsJsonObject();
        JsonObject b = second.getAsJsonObject();
        if (string(a, "name").isEmpty() || string(b, "name").isEmpty()) return null;
        int botPercent = number(header, "botPercent", -1);
        boolean firstBot = bool(a, "level_actor");
        boolean secondBot = bool(b, "level_actor") || (!firstBot && botPercent >= 0);
        String firstName = label(string(a, "name"));
        String secondName = label(string(b, "name"));
        UUID traceId = UUID.fromString(UUID_TEXT.matcher(trace).matches() ? trace : duel);
        return new Entry(path, false, time, firstBot ? botLabel(botPercent, firstName) : firstName,
                secondBot ? botLabel(botPercent, secondName) : secondName, label(string(header, "kit")), traceId);
    }

    private static boolean hasClientReadyEvent(Entry entry) {
        try (var stream = Files.newInputStream(entry.path(), LinkOption.NOFOLLOW_LINKS)) {
            byte[] bytes = stream.readNBytes(MAX_ACK_PREFIX_BYTES + 1);
            String prefix = new String(bytes, StandardCharsets.UTF_8);
            String marker = "\"client_trace_ready\"";
            for (int at = prefix.indexOf(marker); at >= 0; at = prefix.indexOf(marker, at + marker.length())) {
                int end = prefix.indexOf('\n', at);
                if (end < 0) break;
                JsonObject event = parseObject(prefix.substring(prefix.lastIndexOf('\n', at) + 1, end));
                if (event != null && "client_trace_ready".equals(string(event, "event"))
                        && entry.trace().toString().equals(string(event, "trace"))) return true;
            }
            if (bytes.length <= MAX_ACK_PREFIX_BYTES) return readyFooter(prefix);
        } catch (IOException ignored) {
            return false;
        }

        // The footer can retain an acknowledgment that arrived after the bounded prefix.
        try (var channel = Files.newByteChannel(entry.path(), StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            long size = channel.size();
            if (size <= MAX_ACK_PREFIX_BYTES) return false;
            channel.position(size - MAX_HEADER_BYTES);
            var bytes = ByteBuffer.allocate(MAX_HEADER_BYTES);
            while (bytes.hasRemaining() && channel.read(bytes) > 0) {}
            return readyFooter(new String(bytes.array(), 0, bytes.position(), StandardCharsets.UTF_8));
        } catch (IOException ignored) {
            return false;
        }
    }

    private static boolean readyFooter(String text) {
        String suffix = text.stripTrailing();
        JsonObject end = parseObject(suffix.substring(suffix.lastIndexOf('\n') + 1));
        return end != null && "end".equals(string(end, "event")) && bool(end, "clientTraceReady");
    }

    private static JsonObject parseObject(String text) {
        try {
            var value = JsonParser.parseString(text);
            return value.isJsonObject() ? value.getAsJsonObject() : null;
        } catch (JsonParseException ignored) {
            return null;
        }
    }

    private static String string(JsonObject object, String key) {
        var value = object.get(key);
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString() ? value.getAsString() : "";
    }

    private static boolean bool(JsonObject object, String key) {
        var value = object.get(key);
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isBoolean() && value.getAsBoolean();
    }

    private static int number(JsonObject object, String key, int fallback) {
        var value = object.get(key);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) return fallback;
        try {
            return Integer.parseInt(value.getAsString());
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    private static String botLabel(int percent, String name) {
        return percent >= 0 && percent <= 100 ? "Бот-" + percent + "%" : "Бот (" + name + ")";
    }

    private static String filenameField(String value) {
        if (value == null || value.isBlank()) return "неизвестно";
        String normalized = Normalizer.normalize(value, Normalizer.Form.NFC);
        StringBuilder result = new StringBuilder();
        int bytes = 0;
        for (int i = 0; i < normalized.length();) {
            int codePoint = normalized.codePointAt(i);
            i += Character.charCount(codePoint);
            int category = Character.getType(codePoint);
            boolean allowed = Character.isLetterOrDigit(codePoint) || category == Character.NON_SPACING_MARK
                    || category == Character.COMBINING_SPACING_MARK || category == Character.OTHER_SYMBOL
                    || codePoint == '-' || codePoint == '_' || codePoint == '%';
            if (!allowed) codePoint = '-';
            if (codePoint == '-' && (result.isEmpty() || result.charAt(result.length() - 1) == '-')) continue;
            int size = codePoint <= 0x7f ? 1 : codePoint <= 0x7ff ? 2 : codePoint <= 0xffff ? 3 : 4;
            if (bytes + size > FIELD_BYTES) break;
            result.appendCodePoint(codePoint);
            bytes += size;
        }
        if (!result.isEmpty() && result.charAt(result.length() - 1) == '-') result.setLength(result.length() - 1);
        return result.isEmpty() ? "неизвестно" : result.toString();
    }

    private static String label(String value) {
        if (value == null || value.isBlank()) return "неизвестно";
        String cleaned = CONTROL_CHARACTERS.matcher(value).replaceAll(" ").strip();
        if (cleaned.isEmpty()) return "неизвестно";
        int limit = Math.min(80, cleaned.codePointCount(0, cleaned.length()));
        return cleaned.substring(0, cleaned.offsetByCodePoints(0, limit));
    }

    private record Name(boolean client, boolean legacy, String id) {}
    private record Entry(Path path, boolean client, Instant time, String first, String second, String kit, UUID trace) {}

    private static final class Active {
        final Entry entry;
        long countedBytes;
        volatile boolean clientReady;

        Active(Entry entry) {
            this.entry = entry;
        }
    }
}
