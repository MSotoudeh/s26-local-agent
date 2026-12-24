package io.projectir.mobile;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.ArrayList;
import java.util.List;

/** Text exchange only. Never resolve a Hub path against application data or shared storage. */
final class HubWorkspace {
    private static final int LIMIT = 32768;
    private static final List<String> READS = java.util.Arrays.asList("local_file_read", "local_path_stat", "local_path_list");
    private final Path root;

    HubWorkspace(Path base) throws IOException {
        root = base.resolve("hub-exchange");
        Files.createDirectories(root);
        if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) throw new IOException("invalid workspace");
    }

    private Path resolve(String name) throws IOException {
        if (name.equals(".")) return root;
        if (!name.matches("[a-zA-Z0-9][a-zA-Z0-9._-]{0,95}")) throw new IOException("invalid workspace name");
        Path file = root.resolve(name);
        if (Files.isSymbolicLink(file)) throw new IOException("links unsupported");
        return file;
    }

    synchronized JSONObject run(String tool, JSONObject args) throws Exception {
        if (tool.equals("local_batch")) return batch(args);
        if (!READS.contains(tool) && !tool.equals("local_file_write"))
            throw new IllegalArgumentException("unsupported Android agent tool");
        String name = args.getString("path");
        Path file = resolve(name);
        JSONObject out = new JSONObject().put("path", name);
        if (tool.equals("local_path_stat")) {
            boolean exists = Files.exists(file);
            return out.put("exists", exists).put("is_dir", exists && file.equals(root))
                    .put("is_file", Files.isRegularFile(file))
                    .put("size", exists && !file.equals(root) ? Files.size(file) : 0);
        }
        if (tool.equals("local_path_list")) {
            if (!file.equals(root) || args.optInt("depth", 1) != 1) throw new IOException("list . at depth 1");
            int max = Math.min(128, args.optInt("max_entries", 128));
            if (max < 1) throw new IOException("invalid limit");
            List<String> names = new ArrayList<>();
            try (DirectoryStream<Path> files = Files.newDirectoryStream(root)) {
                for (Path child : files) if (Files.isRegularFile(child, LinkOption.NOFOLLOW_LINKS)
                        && !child.getFileName().toString().startsWith(".")) names.add(child.getFileName().toString());
            }
            java.util.Collections.sort(names);
            JSONArray entries = new JSONArray();
            for (String child : names.subList(0, Math.min(names.size(), max)))
                entries.put(run("local_path_stat", new JSONObject().put("path", child)));
            return out.put("entries", entries).put("truncated", names.size() > max);
        }
        if (file.equals(root) || !"utf-8".equalsIgnoreCase(args.optString("encoding", "utf-8")))
            throw new IOException("expected a UTF-8 workspace file");
        boolean exists = Files.exists(file);
        if (exists && (!Files.isRegularFile(file) || Files.size(file) > LIMIT)) throw new IOException("invalid file");
        if (tool.equals("local_file_write")) {
            String mode = args.optString("mode", "rewrite");
            if (!mode.equals("rewrite") && !mode.equals("append")) throw new IOException("invalid mode");
            String text = args.getString("content");
            if (mode.equals("append") && exists) text = read(file) + text;
            byte[] data = text.getBytes(StandardCharsets.UTF_8);
            if (data.length > LIMIT) throw new IOException("file exceeds 32 KiB");
            if (!exists) {
                try (java.util.stream.Stream<Path> children = Files.list(root)) {
                    if (children.limit(128).count() >= 128) throw new IOException("workspace full");
                }
            }
            Path tmp = Files.createTempFile(root, ".tmp", ".txt");
            try {
                Files.write(tmp, data);
                Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } finally { Files.deleteIfExists(tmp); }
            return out.put("size", data.length).put("mode", mode);
        }
        int start = args.optInt("offset_lines", 0), count = args.optInt("limit_lines", 200);
        if (start < 0 || count < 1 || count > 10000) throw new IOException("invalid range");
        String text = read(file);
        int a = 0, end = 0, line = 0;
        while (end < text.length() && line < (long) start + count) {
            int nl = text.indexOf('\n', end);
            end = nl < 0 ? text.length() : nl + 1;
            if (++line <= start) a = end;
        }
        return out.put("content", text.substring(a, end)).put("truncated", end < text.length());
    }

    private static String read(Path file) throws IOException {
        return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(Files.readAllBytes(file))).toString();
    }

    private JSONObject batch(JSONObject args) throws Exception {
        JSONArray ops = args.getJSONArray("operations");
        if (!"sequential".equals(args.optString("mode", "sequential")) || ops.length() < 1 || ops.length() > 8)
            throw new IOException("expected 1-8 sequential reads");
        long started = System.currentTimeMillis();
        java.util.Set<String> ids = new java.util.HashSet<>();
        for (int i = 0; i < ops.length(); i++) {
            String id = ops.getJSONObject(i).optString("id", "op-" + (i + 1));
            if (id.isEmpty() || !ids.add(id)) throw new IOException("invalid or duplicate id");
            JSONObject op = ops.getJSONObject(i);
            if (!READS.contains(op.getString("tool")) || op.optString("id", "").length() > 128)
                throw new IOException("only workspace reads allowed");
            resolve(op.getJSONObject("args").getString("path"));
        }
        JSONArray rows = new JSONArray();
        int failed = 0, skipped = 0;
        for (int i = 0; i < ops.length(); i++) {
            JSONObject op = ops.getJSONObject(i);
            String tool = op.getString("tool");
            JSONObject row = new JSONObject().put("tool", tool).put("id", op.optString("id", "op-" + (i + 1)));
            rows.put(row);
            if (failed > 0 && args.optBoolean("stop_on_error", true)) {
                skipped++;
                row.put("ok", false).put("skipped", true).put("duration_ms", 0)
                    .put("error", new JSONObject().put("type", "Skipped").put("message", "previous read failed"));
                continue;
            }
            long start = System.nanoTime();
            try {
                row.put("result", run(tool, op.getJSONObject("args"))).put("ok", true);
            } catch (Exception e) {
                failed++;
                row.put("ok", false).put("error", new JSONObject().put("type", "ReadError").put("message", "workspace read failed"));

            }
            row.put("duration_ms", (System.nanoTime() - start) / 1000000);
            if (rows.toString().getBytes(StandardCharsets.UTF_8).length > 160000)
                throw new IOException("batch output too large");
        }
        return new JSONObject().put("message_type", "REMOTE_BATCH_RESULT")
                .put("protocol_version", "0.1.0").put("mode", "sequential")
                .put("trace_id", args.isNull("trace_id") ? java.util.UUID.randomUUID().toString() : args.getString("trace_id"))
                .put("operation_count", ops.length()).put("failed", failed).put("skipped", skipped)
                .put("succeeded", ops.length() - failed - skipped).put("results", rows)
                .put("telemetry", new JSONObject().put("agent_started_at_ms", started)
                    .put("agent_finished_at_ms", System.currentTimeMillis())
                    .put("agent_wall_time_ms", System.currentTimeMillis() - started).put("max_concurrency", 1));
    }
}
