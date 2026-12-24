package io.projectir.mobile;

import org.json.JSONArray;
import org.json.JSONObject;
import java.nio.file.Files;
import java.nio.file.Path;

public final class HubWorkspaceTest {
    interface Attempt { void run() throws Exception; }
    static void denied(Attempt f) throws Exception {
        try { f.run(); } catch (java.io.IOException | IllegalArgumentException expected) { return; }
        throw new AssertionError("unexpected success");
    }
    static JSONObject path(String path) throws Exception { return new JSONObject().put("path", path); }
    static JSONObject op(String name) throws Exception {
        return new JSONObject().put("tool","local_file_read").put("args",path(name));
    }
    public static void main(String[] args) throws Exception {
        Path dir = Files.createTempDirectory("workspace-test");
        HubWorkspace w = new HubWorkspace(dir);
        for (String bad : new String[]{"..", "../outside", "/data", ".config", "a/../b", "/a", "a//b", "a\\b", ""})
            denied(() -> w.run("local_path_stat",path(bad)));
        w.run("local_file_write",path("a.txt").put("content","first\n\u0633\u0644\u0627\u0645"));
        w.run("local_file_write",path("a.txt").put("content","\n").put("mode","append"));
        assert w.run("local_file_read",path("a.txt").put("offset_lines",1)).getString("content").equals("\u0633\u0644\u0627\u0645\n");
        assert w.run("local_path_list",path(".")).getJSONArray("entries").length()==1;
        denied(() -> w.run("local_file_write",path("a.txt").put("content","x".repeat(1048577))));
        denied(() -> w.run("local_file_read",path("a.txt").put("encoding","ascii")));
        denied(() -> w.run("local_path_delete",path("a.txt")));
        JSONObject args1 = new JSONObject().put("operations",new JSONArray().put(op("a.txt")).put(op("absent")).put(op("a.txt")));
        JSONObject result = w.run("local_batch",args1);
        assert result.getInt("succeeded")==1 && result.getInt("failed")==1 && result.getInt("skipped")==1;
        assert w.run("local_batch",args1.put("stop_on_error",false)).getInt("succeeded")==2;
        assert w.run("local_batch",args1.put("mode","parallel")).getInt("succeeded")==2;
        for (String tool : new String[]{"local_exec","local_file_write","local_batch"})
            denied(() -> w.run("local_batch",new JSONObject().put("operations",new JSONArray().put(op("a.txt").put("tool",tool)))));
        denied(() -> w.run("local_batch",new JSONObject().put("operations",new JSONArray().put(op("a.txt")).put(op("a.txt").put("id","op-1")))));
        assert w.run("local_path_stat",path("a.txt")).getInt("size")==15;
        String name="demo/\u062a\u0633\u062a \u06f1.txt";
        JSONObject write = new JSONObject().put("tool","local_file_write").put("args",path(name).put("content","a".repeat(220000)));
        JSONArray mix = new JSONArray().put(write).put(op(name));
        denied(() -> w.run("local_batch",new JSONObject().put("mode","parallel").put("operations",mix)));
        assert !w.run("local_path_stat",path(name)).getBoolean("exists");
        assert w.run("local_batch",new JSONObject().put("operations",mix)).getInt("succeeded")==2;
        JSONObject page=w.run("local_file_read",path(name));
        assert page.getBoolean("truncated");
        int offset=page.getInt("next_offset_chars");
        assert offset+w.run("local_file_read",path(name).put("offset_chars",offset)).getString("content").length()==220000;
        assert w.run("local_path_list",path(".").put("depth",2)).getJSONArray("entries").length()==3;
        JSONArray many=new JSONArray();
        for(int i=0;i<64;i++)many.put(op("a.txt"));
        assert w.run("local_batch",new JSONObject().put("mode","parallel").put("operations",many)).getInt("succeeded")==64;
        denied(() -> w.run("local_batch",new JSONObject().put("operations",many.put(op("a.txt")))));
        denied(() -> HubWorkspace.importText(new java.io.ByteArrayInputStream(new byte[]{0})));
        Files.delete(dir.resolve("hub-exchange/"+name));
        Files.delete(dir.resolve("hub-exchange/demo"));
        Files.delete(dir.resolve("hub-exchange/a.txt"));
        Files.delete(dir.resolve("hub-exchange"));
        Files.delete(dir);
        System.out.println("Workspace and batch tests passed");
    }
}
