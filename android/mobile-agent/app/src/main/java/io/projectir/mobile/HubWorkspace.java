package io.projectir.mobile;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.IOException;
import java.io.InputStream;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.stream.Stream;

/** Only the app's non-backed-up exchange directory. No shell or external paths. */
final class HubWorkspace {
    static final int LIMIT = 1024 * 1024;
    private static final int ENTRIES = 512, DEPTH = 8, RESPONSE = 150000;
    private static final Object LOCK = new Object();
    private static final List<String> READS = Arrays.asList("local_file_read","local_path_stat","local_path_list");
    private static final List<String> WRITES = Arrays.asList("local_file_write","local_path_mkdir");
    private final Path root;

    HubWorkspace(Path base) throws IOException {
        root = base.resolve("hub-exchange");
        Files.createDirectories(root);
        if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) throw new IOException("invalid workspace");
    }

    private Path resolve(String name) throws IOException {
        if (name.equals(".")) return root;
        String[] parts = name.split("/", -1);
        if (parts.length > DEPTH || bytes(name) > 400) throw new IOException("path too deep or long");
        Path file = root;
        for (String part : parts) {
            if (!part.matches("[\\p{L}\\p{N}][\\p{L}\\p{N}\\p{M} ._()\\-\u200c]{0,119}")
                    || part.endsWith(".") || part.endsWith(" ") || bytes(part)>200)
                throw new IOException("invalid workspace name");
            file = file.resolve(part);
            if (Files.isSymbolicLink(file)) throw new IOException("links unsupported");
        }
        return file;
    }

    static int bytes(String s) { return s.getBytes(StandardCharsets.UTF_8).length; }

    static String importText(InputStream source) throws IOException {
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        for (int n; (n = source.read(buf)) != -1;) {
            if (data.size() + n > LIMIT) throw new IOException("file exceeds 1 MiB");
            data.write(buf,0,n);
        }
        String text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(data.toByteArray())).toString();
        if (text.indexOf(0) >= 0) throw new IOException("binary file");
        return text;
    }

    private String read(Path file) throws IOException {
        try (InputStream input = Files.newInputStream(file)) { return importText(input); }
    }

    JSONObject run(String tool, JSONObject args) throws Exception {
        synchronized (LOCK) {
            return tool.equals("local_batch") ? batch(args) : single(tool,args,RESPONSE);
        }
    }

    private void quota(Path target, int newSize) throws IOException {
        int count=0;
        long total=newSize;
        for (Path p=target; !p.equals(root) && !Files.exists(p); p=p.getParent()) count++;
        try (Stream<Path> paths=Files.walk(root)) {
            Iterator<Path> it=paths.iterator();
            while(it.hasNext()) {
                Path p=it.next();
                if (p.equals(root)) continue;
                count++;
                if (!target.equals(p) && Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)) total+=Files.size(p);
            }
        }
        if (count>ENTRIES || total>32L*LIMIT) throw new IOException("workspace quota exceeded");
    }

    private void check(String tool, JSONObject args) throws Exception {
        if (!READS.contains(tool) && !WRITES.contains(tool)) throw new IOException("unsupported workspace operation");
        Path p=resolve(args.getString("path"));
        if (args.has("device_id") || args.has("cwd")) throw new IOException("nested target not allowed");
        if (tool.equals("local_file_write") || tool.equals("local_file_read")) {
            if (p.equals(root) || !"utf-8".equalsIgnoreCase(args.optString("encoding","utf-8")))
                throw new IOException("expected a UTF-8 workspace file");
        }
        if (tool.equals("local_file_write")) {
            String mode=args.optString("mode","rewrite");
            if (!mode.equals("rewrite") && !mode.equals("append")) throw new IOException("invalid mode");
            if (!(args.opt("content") instanceof String) || bytes(args.getString("content"))>LIMIT
                    || args.getString("content").indexOf(0)>=0) throw new IOException("invalid UTF-8 text or size");
        }
        if (tool.equals("local_file_read") && (args.optInt("offset_lines",0)<0 ||
                args.optInt("limit_lines",200)<1 || args.optInt("limit_lines",200)>10000 ||
                args.optInt("offset_chars",0)<0)) throw new IOException("invalid range");
        if (tool.equals("local_path_list") && (args.optInt("depth",1)<1 ||
                args.optInt("depth",1)>DEPTH || args.optInt("max_entries",1000)<1))
            throw new IOException("invalid list parameters");
    }

    private JSONObject stat(Path p) throws Exception {
        boolean regular = Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS);
        return new JSONObject().put("path",p.equals(root)?".":root.relativize(p).toString().replace('\\','/'))
                .put("exists",Files.exists(p)).put("is_dir",Files.isDirectory(p,LinkOption.NOFOLLOW_LINKS))
                .put("is_file",regular).put("size",regular ? Files.size(p) : 0);
    }

    private JSONObject single(String tool, JSONObject args, int budget) throws Exception {
        check(tool,args);
        String name=args.getString("path");
        Path p=resolve(name);
        if (tool.equals("local_path_stat")) return stat(p);
        if (tool.equals("local_path_mkdir")) {
            if (Files.exists(p)) {
                if (!Files.isDirectory(p) || !args.optBoolean("exist_ok",true)) throw new IOException("already exists");
            } else {
                quota(p,0);
                if (args.optBoolean("parents",true)) Files.createDirectories(p); else Files.createDirectory(p);
            }
            return stat(p);
        }
        JSONObject out=new JSONObject().put("path",name);
        if (tool.equals("local_path_list")) {
            if (!Files.isDirectory(p)) throw new IOException("expected a directory");
            int max=Math.min(ENTRIES,args.optInt("max_entries",1000));
            JSONArray entries=new JSONArray();
            int left=budget-800;
            try (Stream<Path> stream=Files.walk(p,args.optInt("depth",1))) {
                Iterator<Path> it=stream.filter(q -> !p.equals(q) && !Files.isSymbolicLink(q)
                        && !q.getFileName().toString().startsWith(".")).sorted().iterator();
                while (it.hasNext()) {
                    JSONObject item=stat(it.next());
                    left-=bytes(item.toString())+1;
                    if (left<0 || entries.length()>=max) return out.put("entries",entries).put("truncated",true);
                    entries.put(item);
                }
            }
            return out.put("entries",entries).put("truncated",false);
        }
        if (Files.exists(p) && !Files.isRegularFile(p)) throw new IOException("expected regular file");
        if (tool.equals("local_file_write")) {
            String mode=args.optString("mode","rewrite");
            String text=args.getString("content");
            if (mode.equals("append") && Files.exists(p)) text=read(p)+text;
            byte[] data=text.getBytes(StandardCharsets.UTF_8);
            if (data.length>LIMIT) throw new IOException("file exceeds 1 MiB");
            quota(p,data.length);
            if (args.optBoolean("create_parents",true)) Files.createDirectories(p.getParent());
            Path temp=Files.createTempFile(p.getParent(),".tmp",".txt");
            try {
                Files.write(temp,data);
                Files.move(temp,p,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
            } finally { Files.deleteIfExists(temp); }
            return out.put("size",data.length).put("mode",mode);
        }
        String text=read(p);
        int start=args.optInt("offset_lines",0), count=args.optInt("limit_lines",200);
        int a=0, end=0, line=0;
        while (end<text.length() && line<(long)start+count) {
            int nl=text.indexOf('\n',end);
            end=nl<0?text.length():nl+1;
            if (++line<=start) a=end;
        }
        int offset=args.optInt("offset_chars",0);
        if (offset>end-a || (offset<end-a && Character.isLowSurrogate(text.charAt(a+offset))))
            throw new IOException("invalid character offset");
        a+=offset;
        int finish=a, left=budget-900;
        while(finish<end && left>=6) {
            int cp=text.codePointAt(finish);
            left-=cp<32 || cp=='"' || cp=='\\' || cp=='/' || cp==0x2028 || cp==0x2029 ? 6 :
                    cp<128 ? 1 : cp<2048 ? 2 : cp<65536 ? 3 : 4;
            finish+=Character.charCount(cp);
        }
        if (finish<end) out.put("next_offset_chars",offset+finish-a);
        else if (finish<text.length()) out.put("next_offset_lines",line);
        return out.put("content",text.substring(a,finish)).put("truncated",finish<text.length());
    }

    private JSONObject row(JSONObject op, int i, int budget, boolean skip) throws Exception {
        long start=System.nanoTime();
        String tool=op.getString("tool");
        JSONObject row=new JSONObject().put("tool",tool).put("id",op.optString("id","op-"+(i+1)));
        if (skip) return row.put("ok",false).put("skipped",true).put("duration_ms",0)
                .put("error",new JSONObject().put("type","Skipped").put("message","previous operation failed"));
        try {
            row.put("result",single(tool,op.getJSONObject("args"),budget)).put("ok",true);
        } catch (Exception e) {
            row.put("ok",false).put("error",new JSONObject().put("type","WorkspaceError")
                    .put("message","workspace operation failed"));
        }
        return row.put("duration_ms",(System.nanoTime()-start)/1000000);
    }

    private JSONObject batch(JSONObject args) throws Exception {
        JSONArray ops=args.getJSONArray("operations");
        int n=ops.length();
        String mode=args.optString("mode","sequential");
        boolean parallel="parallel".equals(mode);
        if ((!parallel && !"sequential".equals(mode)) || n<1 || n>64) throw new IOException("invalid batch");
        long started=System.currentTimeMillis();
        Set<String> ids=new HashSet<>();
        List<JSONObject> steps=new ArrayList<>();
        long input=0;
        for(int i=0;i<n;i++) {
            JSONObject op=ops.getJSONObject(i);
            String id=op.optString("id","op-"+(i+1));
            String tool=op.getString("tool");
            if (id.isEmpty() || bytes(id)>128 || !ids.add(id)) throw new IOException("invalid or duplicate id");
            if (parallel && !READS.contains(tool)) throw new IOException("parallel mode is read-only");
            check(tool,op.getJSONObject("args"));
            input+=bytes(op.toString());
            if (input>2L*LIMIT) throw new IOException("batch input too large");
            steps.add(op);
        }
        int threads=parallel ? Math.max(1,Math.min(n,Math.min(4,args.optInt("max_concurrency",4)))) : 1;
        int budget=RESPONSE/n;
        JSONArray rows=new JSONArray();
        boolean skip=false;
        if (parallel) {
            ExecutorService pool=Executors.newFixedThreadPool(threads);
            try {
                List<Future<JSONObject>> results=new ArrayList<>();
                for(int i=0;i<n;i++) {
                    final int index=i;
                    results.add(pool.submit(() -> row(steps.get(index),index,budget,false)));
                }
                for(Future<JSONObject> f:results) rows.put(f.get());
            } finally { pool.shutdownNow(); }
        } else {
            for(int i=0;i<n;i++) {
                JSONObject result=row(steps.get(i),i,budget,skip);
                rows.put(result);
                if (!result.getBoolean("ok") && args.optBoolean("stop_on_error",true)) skip=true;
            }
        }
        int failed=0, skipped=0;
        for(int i=0;i<n;i++) {
            JSONObject item=rows.getJSONObject(i);
            if (item.optBoolean("skipped",false)) skipped++;
            else if (!item.getBoolean("ok")) failed++;
        }
        return new JSONObject().put("message_type","REMOTE_BATCH_RESULT")
                .put("protocol_version","0.1.0").put("mode",mode)
                .put("trace_id",args.isNull("trace_id")?UUID.randomUUID().toString():args.getString("trace_id"))
                .put("operation_count",n).put("failed",failed).put("skipped",skipped)
                .put("succeeded",n-failed-skipped).put("results",rows)
                .put("telemetry",new JSONObject().put("agent_started_at_ms",started)
                    .put("agent_finished_at_ms",System.currentTimeMillis())
                    .put("agent_wall_time_ms",System.currentTimeMillis()-started).put("max_concurrency",threads));
    }
}
