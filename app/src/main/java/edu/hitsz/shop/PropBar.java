package edu.hitsz.shop;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.widget.*;
import edu.hitsz.application.GameScene;
import org.json.*;
import java.util.*;
import java.util.function.BooleanSupplier;

/** Shared inventory controls. Failed or stale use reservations are refunded exactly once. */
public final class PropBar extends HorizontalScrollView {
    private final Activity activity;
    private final GameScene scene;
    private final BooleanSupplier playable;
    private final ShopApi api;
    private final Button[] buttons=new Button[5];
    private final Handler main=new Handler(Looper.getMainLooper());
    private boolean busy,closed,queued;
    private final int[] counts=new int[5];
    private Pending current;
    private static final class Pending {
        String request,item,action;
        Pending(String request,String item,String action) { this.request=request; this.item=item; this.action=action; }
    }
    public PropBar(Activity activity,GameScene scene,BooleanSupplier playable) {
        super(activity); this.activity=activity; this.scene=scene; this.playable=playable;
        api=new ShopApi(ShopSettings.host(activity),ShopSettings.port(activity),ShopSettings.player(activity));
        setFillViewport(true);
        LinearLayout row=new LinearLayout(activity); row.setBackgroundColor(0xfff4f4f4);
        addView(row,new android.widget.FrameLayout.LayoutParams(-1,-2));
        for(int i=0;i<buttons.length;i++) {
            int index=i;
            buttons[i]=new Button(activity);
            buttons[i].setMinWidth(0); buttons[i].setMinimumWidth(0);
            buttons[i].setTextSize(12); buttons[i].setPadding(2,4,2,4);
            row.addView(buttons[i],new LinearLayout.LayoutParams(0,-2,1));
            buttons[i].setOnClickListener(view -> use(index));
        }
        refresh(); recover(); updateButtons();
    }
    private void updateButtons() {
        for(int i=0;i<5;i++) {
            buttons[i].setText(PropLabels.NAMES[i]+" ×"+counts[i]);
            buttons[i].setEnabled(!closed && !busy && playable.getAsBoolean() && !scene.snapshot().gameOver && counts[i]>0);
            buttons[i].setTextColor(buttons[i].isEnabled()?0xff173b58:0xff777777);
        }
    }
    public void stateChanged() { updateButtons(); }
    private void refresh() {
        api.account((data,error) -> {
            if(closed) return;
            if(data!=null) {
                JSONObject inv=data.optJSONObject("inventory");
                for(int i=0;i<5;i++) counts[i]=inv==null?0:inv.optInt(PropLabels.IDS[i]);
            }
            updateButtons();
        });
    }
    private void use(int index) {
        if(closed || busy || !playable.getAsBoolean() || scene.snapshot().gameOver) return;
        busy=true; scene.setShopHold(true); updateButtons();
        current=new Pending(UUID.randomUUID().toString(),PropLabels.IDS[index],"cancel");
        persist(current); reserve(current);
    }
    private void reserve(Pending pending) {
        api.use(pending.item,pending.request,"reserve",(data,error) -> {
            if(closed || !playable.getAsBoolean()) { settle(pending,"cancel"); release(); return; }
            if(error!=null) {
                if(error.retryable) {
                    new android.app.AlertDialog.Builder(activity).setMessage(error.getMessage())
                            .setPositiveButton("重试",(dialog,which)->reserve(pending))
                            .setNegativeButton("取消使用",(dialog,which)->{ settle(pending,"cancel"); release(); })
                            .setCancelable(false).show();
                } else { settle(pending,"cancel"); release(); Toast.makeText(activity,error.getMessage(),Toast.LENGTH_LONG).show(); }
                return;
            }
            if(!"RESERVED".equals(data.optString("useState")) || !playable.getAsBoolean() || scene.snapshot().gameOver) {
                settle(pending,"cancel"); release(); return;
            }
            queued=true;
            scene.usePurchasedProp(pending.request,pending.item,used -> {
                queued=false; settle(pending,used?"commit":"cancel"); release();
            });
        });
    }
    private void release() {
        current=null; busy=false; scene.setShopHold(false);
        if(!closed) { refresh(); updateButtons(); }
    }
    private String key(Pending p) { return "use_"+api.host+":"+api.port+"_"+p.request; }
    private void persist(Pending p) {
        ShopSettings.prefs(activity).edit().putString(key(p),p.item+":"+p.action).commit();
    }
    private void settle(Pending p,String action) {
        p.action=action; persist(p);
        api.use(p.item,p.request,action,(data,error) -> {
            if(error==null || !error.retryable) {
                ShopSettings.prefs(activity).edit().remove(key(p)).commit();
                if(!closed) refresh();
            } else if(!closed) main.postDelayed(() -> settle(p,action),5000);
        });
    }
    private void recover() {
        String prefix="use_"+api.host+":"+api.port+"_";
        for(Map.Entry<String,?> entry:ShopSettings.prefs(activity).getAll().entrySet()) {
            if(!entry.getKey().startsWith(prefix) || !(entry.getValue() instanceof String)) continue;
            String[] parts=((String)entry.getValue()).split(":");
            if(parts.length==2) settle(new Pending(entry.getKey().substring(prefix.length()),parts[0],parts[1]),parts[1]);
        }
    }
    public void close() {
        closed=true;
        scene.cancelPendingShopUses();
        if(current!=null && !queued) { settle(current,"cancel"); current=null; }
        scene.setShopHold(false); updateButtons();
    }
}
