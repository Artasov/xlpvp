package com.xlpvp.trace;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;

/** Standalone filesystem checks. Compile with DuelTraceFiles and Gson, then run this main. */
public final class DuelTraceFilesTest {
    private static final Instant TIME = Instant.parse("2026-12-18T08:13:17Z");
    private static final UUID DUEL = id(900);
    private static final DateTimeFormatter FILE_TIME = DateTimeFormatter.ofPattern("uuuu-MM-dd_HH-mm-ss", Locale.ROOT)
            .withZone(ZoneOffset.UTC);

    public static void main(String[] args) throws Exception {
        Path home = Files.createTempDirectory("duel-trace-test-");
        try {
            namingAndLiveList(home.resolve("naming"));
            oldAndNewAcknowledgments(home.resolve("list"));
            retentionAndParallelWriters(home.resolve("rotation"), home);
            serverBudget(home.resolve("budget"));
            System.out.println("PASS naming, live list, legacy traces, ACK recovery, retention, concurrent writers, symlink protection and server byte quota");
        } finally {
            try (var files = Files.walk(home)) {
                for (Path file : files.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(file);
            }
        }
    }

    private static void serverBudget(Path dir) throws IOException {
        long limit = 200L * 1024 * 1024;
        DuelTraceFiles.serverStarted(dir);
        check(!Files.exists(dir), "Startup created an unused directory");
        Files.createDirectories(dir);
        Path foreign = named(dir, TIME.minusSeconds(20), false, id(600));
        Files.writeString(foreign, serverHeader(TIME.minusSeconds(20), id(601), -1));
        Path client = named(dir, TIME.minusSeconds(15), true, id(602));
        sparse(client, clientHeader(TIME.minusSeconds(15), id(602)), limit + 1);

        // Recreate a previous process, including a trace interrupted before the final event.
        Instant old = TIME.minusSeconds(10);
        Path legacy = dir.resolve(old.toString().replace(':', '-') + "_" + DUEL + "_123456.jsonl");
        sparse(legacy, serverHeader(old, id(603), -1), 4096);
        Path middle = named(dir, TIME, false, id(604));
        sparse(middle, serverHeader(TIME, id(604), -1), 8192);
        Path newest = named(dir, TIME.plusSeconds(1), false, id(605));
        sparse(newest, serverHeader(TIME.plusSeconds(1), id(605), -1), limit - 8192);
        DuelTraceFiles.serverStarted(dir);
        check(!Files.exists(legacy) && Files.exists(middle) && Files.exists(newest), "Startup failed to keep exactly 200 MiB");
        DuelTraceFiles.serverStarted(dir);
        check(Files.exists(middle), "Rotation at the exact limit was not idempotent");

        Path active = DuelTraceFiles.create(dir, false, old, "Alice", "Bob", "Sword", id(606));
        Files.writeString(active, serverHeader(old, id(606), -1), StandardOpenOption.WRITE);
        DuelTraceFiles.serverFlushed(active);
        check(Files.exists(active) && !Files.exists(middle) && Files.exists(newest), "Oldest active trace displaced or not counted");
        Files.writeString(active, " ".repeat(8192 - (int) Files.size(active)), StandardOpenOption.APPEND);
        DuelTraceFiles.serverFlushed(active);
        DuelTraceFiles.serverFlushed(active);
        check(Files.exists(newest), "Repeated flush double-counted active bytes");
        Files.writeString(active, "\n", StandardOpenOption.APPEND);
        DuelTraceFiles.serverFlushed(active);
        check(Files.exists(active) && !Files.exists(newest), "One byte over the limit did not rotate the completed file");

        Path huge = named(dir, TIME.plusSeconds(2), false, id(607));
        sparse(huge, serverHeader(TIME.plusSeconds(2), id(607), -1), limit + 1);
        DuelTraceFiles.closed(active);
        check(!Files.exists(huge) && !Files.exists(active), "Oversized closed file survived or skipped older files");
        check(Files.exists(foreign) && Files.size(client) == limit + 1, "Quota included client or mismatched content");
    }

    private static void sparse(Path file, String header, long bytes) throws IOException {
        try (var out = FileChannel.open(file, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, StandardOpenOption.SPARSE)) {
            ByteBuffer prefix = StandardCharsets.UTF_8.encode(header);
            while (prefix.hasRemaining()) out.write(prefix);
            out.position(bytes - 1).write(ByteBuffer.wrap(new byte[]{'\n'}));
        }
    }

    private static void namingAndLiveList(Path dir) throws IOException {
        UUID trace = id(1);
        String first = "Кансаи_玩家";
        String second = "Бот-90%";
        String kit = "../меч:" + "🐉".repeat(80);
        Path path = DuelTraceFiles.create(dir, false, TIME, first, second, kit, trace);
        String name = path.getFileName().toString();
        check(path.getParent().equals(dir.toRealPath()) && name.startsWith("2026-12-18_08-13-17_Кансаи_玩家_Бот-90%_меч-"), name);
        check(name.endsWith("_Сервер_" + trace + ".jsonl"), name);
        check(name.getBytes(StandardCharsets.UTF_8).length <= 255, "Filename exceeded a POSIX name component");
        if (dir.getFileSystem().supportedFileAttributeViews().contains("posix")) {
            check(Files.getPosixFilePermissions(path).equals(PosixFilePermissions.fromString("rw-------")), "Trace permissions were not 0600");
        }
        try {
            DuelTraceFiles.create(dir, false, TIME, first, second, kit, trace);
            throw new AssertionError("Duplicate trace overwrote the original");
        } catch (FileAlreadyExistsException expected) {
            check(Files.size(path) == 0, "Duplicate attempt modified the file");
        }

        String live = DuelTraceFiles.list(dir).getFirst();
        check(live.startsWith("2026-12-18 08:13:17 · Кансаи_玩家 vs Бот-90% · ") && !live.contains(" · Клиент"), live);
        DuelTraceFiles.clientReady(path);
        check(DuelTraceFiles.list(dir).getFirst().endsWith(" · Сервер · Клиент · abcd0001"), "Live ACK was not reflected");
        DuelTraceFiles.closed(path);
        check(!Files.exists(path), "Failed empty recording was kept");
    }

    private static void oldAndNewAcknowledgments(Path dir) throws IOException {
        Files.createDirectories(dir);
        var old = TIME.minusSeconds(3);
        Path legacyServer = dir.resolve(old.toString().replace(':', '-') + "_" + DUEL + "_123456.jsonl");
        UUID legacyTrace = id(2);
        Files.writeString(legacyServer, (serverHeader(old, legacyTrace, -1) + acknowledgment(legacyTrace)).replace("\n", "\r\n"));
        Path oldClient = dir.resolve("client-" + legacyTrace + "-987654321.jsonl");
        Files.writeString(oldClient, clientHeader(old, legacyTrace));

        Path late = named(dir, TIME.plusSeconds(1), false, id(3));
        String rows = ("{\"event\":\"tick\",\"comment\":\"" + "x".repeat(80) + "\"}\n").repeat(1000);
        Files.writeString(late, serverHeader(TIME.plusSeconds(1), id(3), 90) + rows
                + "{\"event\":\"end\",\"clientTraceReady\":true}\n");
        Path compact = named(dir, TIME.plusSeconds(2), false, id(4));
        Files.writeString(compact, serverHeader(TIME.plusSeconds(2), id(4), 0)
                + "{\"event\":\"end\",\"clientTraceReady\":true}\n");
        Path wrongTrace = named(dir, TIME.plusSeconds(3), false, id(5));
        Files.writeString(wrongTrace, serverHeader(TIME.plusSeconds(3), id(5), -1) + acknowledgment(id(6))
                + "{\"event\":\"marker\",\"name\":\"client_trace_ready\"}\n");
        Files.writeString(named(dir, TIME.plusSeconds(10), false, id(7)),
                serverHeader(TIME.plusSeconds(10), id(7), -1).replace(DUEL.toString(), "not-a-uuid"));

        var rowsInList = DuelTraceFiles.list(dir);
        check(rowsInList.size() == 4, rowsInList.toString());
        check(rowsInList.get(0).endsWith(" · Сервер · abcd0005"), rowsInList.toString());
        check(rowsInList.get(1).endsWith(" · Сервер · Клиент · abcd0004") && rowsInList.get(1).contains("Бот-0%"), rowsInList.toString());
        check(rowsInList.get(2).endsWith(" · Сервер · Клиент · abcd0003") && rowsInList.get(2).contains("Бот-90%"), rowsInList.toString());
        check(rowsInList.getLast().endsWith(" · Сервер · Клиент · abcd0002"), rowsInList.toString());
    }

    private static void retentionAndParallelWriters(Path dir, Path home) throws Exception {
        Files.createDirectories(dir);
        Path foreign = dir.resolve("players.jsonl");
        Files.writeString(foreign, "foreign\n");
        Path lookalike = named(dir, TIME.minusSeconds(9999), false, id(7));
        Files.writeString(lookalike, "{\"event\":\"start\",\"format\":1,\"trace\":\"" + id(7) + "\"}\n");
        Path outside = home.resolve("outside.jsonl");
        Files.writeString(outside, serverHeader(TIME.plusSeconds(998), id(8), -1));
        Path link = named(dir, TIME.plusSeconds(998), false, id(8));
        boolean symlinkSupported = true;
        try {
            Files.createSymbolicLink(link, outside);
        } catch (IOException | UnsupportedOperationException unavailable) {
            symlinkSupported = false;
            System.out.println("Symlink test unavailable: " + unavailable.getMessage());
        }

        Path oldestServer = named(dir, TIME.minusSeconds(150), false, id(49));
        Files.writeString(oldestServer, serverHeader(TIME.minusSeconds(150), id(49), -1));
        Path oldestClient = dir.resolve("client-" + id(50) + "-776655.jsonl");
        Files.writeString(oldestClient, clientHeader(TIME.minusSeconds(150), id(50)));
        for (int i = 0; i < 105; i++) {
            Instant time = TIME.plusSeconds(i);
            Files.writeString(named(dir, time, false, id(100 + i)), serverHeader(time, id(100 + i), -1));
            Files.writeString(named(dir, time, true, id(300 + i)), clientHeader(time, id(300 + i)));
        }

        Path activeServer = DuelTraceFiles.create(dir, false, TIME.minusSeconds(600), "Alice", "Bob", "Sword", id(501));
        Path activeClient = DuelTraceFiles.create(dir, true, TIME.minusSeconds(600), "Alice", "Bob", "Sword", id(502));
        Files.writeString(activeServer, serverHeader(TIME.minusSeconds(600), id(501), -1), StandardOpenOption.WRITE);
        Files.writeString(activeClient, clientHeader(TIME.minusSeconds(600), id(502)), StandardOpenOption.WRITE);

        try (var writers = Executors.newFixedThreadPool(2)) {
            writers.invokeAll(java.util.List.<Callable<Void>>of(
                    () -> { finish(dir, false, id(503)); return null; },
                    () -> { finish(dir, true, id(504)); return null; })).forEach(result -> {
                        try {
                            result.get();
                        } catch (Exception problem) {
                            throw new AssertionError(problem);
                        }
                    });
        }
        check(Files.exists(activeServer) && Files.exists(activeClient), "Rotation deleted an active writer's file");
        check(!Files.exists(oldestServer) && !Files.exists(oldestClient), "Old traces were not pruned");
        check(Files.exists(lookalike) && Files.exists(foreign), "Rotation removed foreign content");
        if (symlinkSupported) check(Files.isSymbolicLink(link) && Files.exists(outside), "Rotation followed a symlink");
        var list = DuelTraceFiles.list(dir);
        check(list.size() == 100 && list.getFirst().endsWith("abcd01f7") && list.getLast().endsWith("abcd01f5"), list.toString());
        try (var files = Files.newDirectoryStream(dir, "*_Клиент_*.jsonl")) {
            int count = 0;
            for (Path ignored : files) count++;
            check(count == 100, "Client quota mismatch: " + count);
        }
        DuelTraceFiles.closed(activeServer);
        DuelTraceFiles.closed(activeClient);
    }

    private static void finish(Path dir, boolean client, UUID trace) throws IOException {
        Instant time = TIME.plusSeconds(1000);
        Path file = DuelTraceFiles.create(dir, client, time, "Alice", "Bob", "Sword", trace);
        try {
            Files.writeString(file, client ? clientHeader(time, trace) : serverHeader(time, trace, -1), StandardOpenOption.WRITE);
        } finally {
            DuelTraceFiles.closed(file);
        }
    }

    private static Path named(Path dir, Instant time, boolean client, UUID trace) {
        return dir.resolve(FILE_TIME.format(time) + "_Alice_Bob_Sword_" + (client ? "Клиент" : "Сервер") + "_" + trace + ".jsonl");
    }

    private static JsonObject header(Instant time, UUID trace) {
        JsonObject header = new JsonObject();
        header.addProperty("format", 1);
        header.addProperty("utc", time.toString());
        header.addProperty("trace", trace.toString());
        header.addProperty("duel", DUEL.toString());
        header.addProperty("event", "start");
        return header;
    }

    private static String serverHeader(Instant time, UUID trace, int percent) {
        JsonObject header = header(time, trace);
        header.addProperty("kit", "Sword");
        header.addProperty("botPercent", percent);
        JsonArray players = new JsonArray();
        for (String name : new String[]{"Alice", "Bob"}) {
            JsonObject player = new JsonObject();
            player.addProperty("name", name);
            if (percent >= 0 && name.equals("Bob")) player.addProperty("level_actor", true);
            players.add(player);
        }
        header.add("players", players);
        return header + "\n";
    }

    private static String clientHeader(Instant time, UUID trace) {
        JsonObject header = header(time, trace);
        header.addProperty("actor", id(11).toString());
        header.addProperty("opponent", id(12).toString());
        return header + "\n";
    }

    private static String acknowledgment(UUID trace) {
        return "{\"event\":\"client_trace_ready\",\"trace\":\"" + trace + "\"}\n";
    }

    private static UUID id(int number) {
        return new UUID(0xabcd000000004000L + ((long) number << 32), 0x8000000000000000L + number);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
