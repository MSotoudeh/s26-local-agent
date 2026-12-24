package io.projectir.mobile;

import android.app.Activity;
import android.app.KeyguardManager;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Rect;
import android.os.*;
import android.provider.Settings;
import android.util.Base64;
import android.view.View;
import android.widget.*;
import java.io.ByteArrayOutputStream;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.lang.ref.WeakReference;
import org.json.JSONArray;
import org.json.JSONObject;

/** Shares only the view hierarchy created here. No window capture or input injection. */
public final class MobilePanel extends Activity {
    private static volatile WeakReference<MobilePanel> active=new WeakReference<>(null);
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final long LIFETIME=600000L;
    private final Map<String,View> targets=new LinkedHashMap<>();
    private final Runnable expire=this::stop;
    private long deadline;
    private boolean control;
    private String revision, page="home", note="", check="No input checked";
    private ScrollView viewport;
    private LinearLayout body;
    private TextView header;
    private int dp(int n){return Math.round(n*getResources().getDisplayMetrics().density);}

    static boolean active() { return active.get()!=null; }
    private void changed(){revision=UUID.randomUUID().toString().replace("-","");}

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout box=new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundColor(Color.rgb(245,248,251));
        box.setPadding(dp(16),dp(40),dp(16),dp(28));
        header=label("Project IR   /   Phone panel",20);
        box.addView(header);
        Button end=button("Stop sharing and close",this::stop);
        box.addView(end);
        viewport=new ScrollView(this);
        viewport.setBackgroundColor(Color.WHITE);
        body=new LinearLayout(this);
        body.setPadding(dp(12),dp(10),dp(12),dp(18));
        body.setOrientation(LinearLayout.VERTICAL);
        viewport.addView(body);
        box.addView(viewport,new LinearLayout.LayoutParams(-1,0,1));
        setContentView(box);
        body.addView(label("Only this panel will be visible to authorized Hub connections for up to 10 minutes. Leaving it stops sharing. Never enter private data.",17));
        body.addView(label("Interaction allows scrolling, test text, navigation and opening Battery settings, Calculator or Clock. Other apps stay outside the session.",15));
        body.addView(button("Share panel for viewing",()->begin(false)));
        body.addView(button("Share and allow interaction",()->begin(true)));
        viewport.setOnScrollChangeListener((v,x,y,oldX,oldY)->changed());
        viewport.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->changed());
    }

    private TextView label(String value,int sp){
        TextView t=new TextView(this);
        t.setTextColor(Color.rgb(22,51,75)); t.setTextSize(sp);
        t.setPadding(0,dp(9),0,dp(9)); t.setText(value);
        return t;
    }

    private Button button(String text,Runnable action){
        Button b=new Button(this);
        b.setText(text); b.setAllCaps(false); b.setMinHeight(dp(52));
        b.setFilterTouchesWhenObscured(true);
        b.setOnClickListener(v->action.run());
        return b;
    }

    private void begin(boolean allow){
        if(!hasWindowFocus() || getSystemService(KeyguardManager.class).isDeviceLocked()) return;
        control=allow;
        deadline=SystemClock.elapsedRealtime()+LIFETIME;
        header.setText(allow?"Sharing   /   Interaction on":"Sharing   /   View only");
        active=new WeakReference<>(this);
        MAIN.postDelayed(expire,LIFETIME);
        show("home");
    }

    private void clear(){
        if(active.get()==this) active.clear();
        control=false;
        MAIN.removeCallbacks(expire);
    }

    private void stop(){clear();finish();}
    @Override protected void onPause(){if(active.get()==this)stop();super.onPause();}
    @Override protected void onDestroy(){clear();super.onDestroy();}

    private void target(String id,String text,Runnable action){
        Button b=button(text,action);
        body.addView(b);targets.put(id,b);
    }

    private void show(String name){
        page=name;changed();body.removeAllViews();targets.clear();
        if(name.equals("home")){
            body.addView(label("Device overview",23));
            body.addView(label(Build.MODEL+"  /  Android "+Build.VERSION.RELEASE,16));
            target("battery","Battery",()->show("battery"));
            target("details","Device details",()->show("details"));
            body.addView(label("Text test",21));
            target("note",note.isEmpty()?"Test note (empty)":note,()->show("note"));
            target("check","Check note",()->{
                check="Note length: "+note.codePointCount(0,note.length());
                show("home");
            });
            body.addView(label(check,15));
            body.addView(label("The test note is in memory only. Use mobile_type to replace it.",15));
            body.addView(label("Opening another app ends this session. Approved destinations are Battery settings, Calculator and Clock.",15));
            body.setMinimumHeight(viewport.getHeight()+dp(100));
        } else {
            body.setMinimumHeight(0);
            target("home","Return to overview",()->show("home"));
            if(name.equals("battery")){
                BatteryManager bm=getSystemService(BatteryManager.class);
                body.addView(label("Battery",22));
                body.addView(label(bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)+"%",32));
                body.addView(label(bm.isCharging()?"Charging":"On battery",16));
                body.addView(label(getSystemService(PowerManager.class).isPowerSaveMode()?"Power saver enabled":"Power saver off",16));
            } else if(name.equals("details")){
                body.addView(label("Device details",22));
                body.addView(label(Build.MANUFACTURER+" "+Build.MODEL,17));
                body.addView(label("Android "+Build.VERSION.RELEASE+" / API "+Build.VERSION.SDK_INT,16));
                body.addView(label("UI bridge: "+(UiAccessibilityService.instance()!=null?"ready":"inactive"),16));
                body.addView(label("Agent: "+AgentService.runtimeState,16));
            } else {
                body.addView(label("Test note",22));body.addView(label(note,16));
            }
        }
        viewport.scrollTo(0,0);
    }

    private Rect bounds(View v){
        int[] a=new int[2],b=new int[2];
        viewport.getLocationInWindow(a);v.getLocationInWindow(b);
        Rect r=new Rect(b[0]-a[0],b[1]-a[1],b[0]-a[0]+v.getWidth(),b[1]-a[1]+v.getHeight());
        if(!r.intersect(0,0,viewport.getWidth(),viewport.getHeight()))r.setEmpty();
        return r;
    }

    private JSONObject view(boolean image) throws Exception {
        int w=viewport.getWidth(), h=viewport.getHeight();
        JSONObject out=status("OK").put("revision",revision).put("page",page)
            .put("control",control).put("width",w).put("height",h)
            .put("scroll_y",viewport.getScrollY()).put("remaining_ms",Math.max(0,deadline-SystemClock.elapsedRealtime()));
        if(image){
            float scale=Math.min(1f,960f/Math.max(w,h));
            Bitmap bmp=Bitmap.createBitmap(Math.max(1,Math.round(w*scale)),Math.max(1,Math.round(h*scale)),Bitmap.Config.ARGB_8888);
            try {
                Canvas canvas=new Canvas(bmp);canvas.drawColor(Color.WHITE);canvas.scale(scale,scale);
                viewport.draw(canvas);
                ByteArrayOutputStream bytes=new ByteArrayOutputStream();
                if(!bmp.compress(Bitmap.CompressFormat.JPEG,82,bytes)||bytes.size()>295000) return status("IMAGE_TOO_LARGE");
                return out.put("image_width",bmp.getWidth()).put("image_height",bmp.getHeight())
                        .put("image",Base64.encodeToString(bytes.toByteArray(),Base64.NO_WRAP));
            } finally { bmp.recycle(); }
        }
        JSONArray nodes=new JSONArray();
        for(int i=0;i<body.getChildCount();i++){
            View v=body.getChildAt(i);
            Rect r=bounds(v);
            if(r.isEmpty() || !(v instanceof TextView))continue;
            JSONObject item=new JSONObject().put("text",((TextView)v).getText().toString())
                    .put("bounds",new JSONArray().put(r.left).put(r.top).put(r.right).put(r.bottom));
            for(Map.Entry<String,View> entry:targets.entrySet())
                if(entry.getValue()==v)item.put("element",entry.getKey());
            nodes.put(item);
        }
        return out.put("nodes",nodes);
    }

    static JSONObject status(String code){
        JSONObject out=new JSONObject();
        try {out.put("status",code);} catch(Exception impossible){throw new AssertionError();}
        return out;
    }

    private JSONObject handle(JSONObject request) throws Exception {
        if(active.get()!=this || !hasWindowFocus() || isFinishing() || getSystemService(KeyguardManager.class).isDeviceLocked()
                || SystemClock.elapsedRealtime()>=deadline) return status("PANEL_CLOSED");
        if(viewport.isLayoutRequested() || viewport.getWidth()==0 || viewport.getHeight()==0)return status("LAYOUT_PENDING");
        String command=request.getString("name");
        if(command.equals("mobile_ui_tree"))return view(false);
        if(command.equals("mobile_screenshot"))return view(true);
        if(!control)return status("VIEW_ONLY");
        if(!revision.equals(request.optString("revision")))return status("STALE_REVISION");
        changed();
        switch(command){
            case "mobile_click_element":
            case "mobile_tap":
                View match=null;
                for(Map.Entry<String,View> entry:targets.entrySet()){
                    Rect r=bounds(entry.getValue());
                    if(!r.isEmpty() && (command.equals("mobile_tap")?
                            r.contains(request.getInt("x"),request.getInt("y")):
                            entry.getKey().equals(request.optString("element"))))match=entry.getValue();
                }
                if(match==null || !match.performClick())return status("NO_TARGET");
                break;
            case "mobile_swipe":
                String direction=request.optString("direction");
                if(!"up".equals(direction) && !"down".equals(direction))return status("INVALID_REQUEST");
                int y=viewport.getScrollY();
                viewport.scrollBy(0,("up".equals(direction)?1:-1)*viewport.getHeight()*3/4);
                if(y==viewport.getScrollY())return status("AT_EDGE");
                break;
            case "mobile_type":
                String text=request.getString("text");
                if(text.length()>512)return status("INVALID_REQUEST");
                note=text;check="No input checked";show("note");break;
            case "mobile_back":
                if("home".equals(page)){stop();return status("OK").put("closed",true);}
                show("home");break;
            case "mobile_launch_app":
                Intent intent;
                switch(request.getString("destination")){
                    case "battery_settings":intent=new Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS);break;
                    case "clock":intent=new Intent(android.provider.AlarmClock.ACTION_SHOW_ALARMS);break;
                    case "calculator":intent=Intent.makeMainSelectorActivity(Intent.ACTION_MAIN,Intent.CATEGORY_APP_CALCULATOR);break;
                    default:return status("INVALID_REQUEST");
                }
                try { startActivity(intent); }
                catch(android.content.ActivityNotFoundException | SecurityException unavailable){return status("DESTINATION_UNAVAILABLE");}
                stop();return status("OK").put("closed",true).put("launch_requested",true);
            default:return status("INVALID_REQUEST");
        }
        return status("OK").put("page",page).put("refresh_tree",true);
    }

    static void dispatch(JSONObject request,java.util.function.BooleanSupplier valid,
                         java.util.function.Consumer<JSONObject> reply){
        long arrival=SystemClock.elapsedRealtime();
        MobilePanel session=active.get();
        MAIN.post(()->{
            if(!valid.getAsBoolean())return;
            JSONObject response;
            try {
                if(session==null || session!=active.get())response=status("PANEL_CLOSED");
                else if(SystemClock.elapsedRealtime()-arrival>3000)response=status("EXPIRED");
                else if(request.optInt("protocol")!=1)response=status("INCOMPATIBLE_PROTOCOL");
                else response=session.handle(request);
            } catch(Exception e){response=status("PANEL_ERROR");}
            if(valid.getAsBoolean())reply.accept(response);
        });
    }
}
