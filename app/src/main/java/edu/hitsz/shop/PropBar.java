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
// 先 use→reserve→GameScene 命令队列→settle，再看 recover/close。
// 购买增加背包；使用才触发效果。单人、双人复用本类，各使用本人服务端库存。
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
    // 先置 busy 防连点，并暂缓本地世界推进；持久化请求后向服务端预留库存。
    private void use(int index) {
        if(closed || busy || !playable.getAsBoolean() || scene.snapshot().gameOver) return;
        busy=true; scene.setShopHold(true); updateButtons();
        // busy 防重复点击，shopHold 暂缓自己世界的 tick；接收比分和网络心跳仍继续，对手场景不受影响。
        current=new Pending(UUID.randomUUID().toString(),PropLabels.IDS[index],"cancel");
        persist(current); reserve(current);
    }
    // HTTP 返回成功仍需检查页面可玩且当前局未结束；失效请求走 cancel 返还库存。
    // 效果只交给 GameScene 执行，回调 used=true 才 commit，失败则 cancel。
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
                // used 是游戏线程返回的效果执行结果；成功才确认消耗，失败则返还，购买入库与局内生效是两件事。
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
    // 先保存最终确认/取消意图，再发送；网络失败沿用同一请求重试，避免重复扣退。
    private void settle(Pending p,String action) {
        p.action=action; persist(p);
        api.use(p.item,p.request,action,(data,error) -> {
            if(error==null || !error.retryable) {
                ShopSettings.prefs(activity).edit().remove(key(p)).commit();
                if(!closed) refresh();
            } else if(!closed) main.postDelayed(() -> settle(p,action),5000);
        });
    }
    // 恢复此服务器的待处理操作，继续确认或取消；这不是任意崩溃点下的分布式原子事务。
    // 本地效果与远端库存不能用同一个 SQLite 事务包住，需理解课堂实现的恢复边界。
    private void recover() {
        String prefix="use_"+api.host+":"+api.port+"_";
        for(Map.Entry<String,?> entry:ShopSettings.prefs(activity).getAll().entrySet()) {
            if(!entry.getKey().startsWith(prefix) || !(entry.getValue() instanceof String)) continue;
            String[] parts=((String)entry.getValue()).split(":");
            if(parts.length==2) settle(new Pending(entry.getKey().substring(prefix.length()),parts[0],parts[1]),parts[1]);
        }
    }
    // 离开场景先取消尚未执行的游戏命令；已经执行的效果仍按其结果进行确认。
    public void close() {
        closed=true;
        scene.cancelPendingShopUses();
        if(current!=null && !queued) { settle(current,"cancel"); current=null; }
        scene.setShopHold(false); updateButtons();
    }
}
