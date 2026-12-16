package edu.hitsz.shop;

import android.app.Activity;
import android.app.AlertDialog;
import android.view.*;
import android.widget.*;
import org.json.*;
import java.util.*;

/** Reusable shop list for standalone, solo preparation and battle preparation screens. */
// ShopActivity 和联机准备页嵌入同一组件。
// 学习顺序：refresh→showAccount→buy→performPurchase，广告按钮留到学习 10。
public final class ShopPanel extends LinearLayout {
    private final Activity activity;
    private final TextView balance;
    private final CatalogAdapter adapter;
    private final ShopApi api;
    private boolean enabled=true,busy,disposed;
    private RewardAdDialog ad;
    private Runnable availability=() -> { };
    public ShopPanel(Activity activity) {
        super(activity);
        this.activity=activity;
        setOrientation(VERTICAL);
        setBackgroundColor(0xfffafafa);
        setPadding(12,8,12,8);
        api=new ShopApi(ShopSettings.host(activity),ShopSettings.port(activity),ShopSettings.player(activity));
        balance=new TextView(activity); balance.setTextColor(0xff222222); balance.setTextSize(18);
        addView(balance);
        LinearLayout actions=new LinearLayout(activity);
        Button refresh=new Button(activity); refresh.setText("刷新余额与背包");
        refresh.setOnClickListener(view -> { if(!busy) refresh(); });
        Button earn=new Button(activity); earn.setText("获取点券");
        earn.setText("看广告 +200点券");
        // coins 用途不绑定对局；播放成功后查询服务端余额，不在本地加钱。
        earn.setOnClickListener(view -> {
            if(!enabled || busy || disposed) return;
            busy(true);
            ad=new RewardAdDialog(activity,"coins","",grant -> {
                ad=null; if(!alive()) return;
                busy(false); refresh();
                Toast.makeText(activity,grant==null?"未完成观看，不发放点券":"已获得200点券",Toast.LENGTH_SHORT).show();
            }); ad.show();
        });
        actions.addView(refresh,new LinearLayout.LayoutParams(0,-2,1));
        actions.addView(earn,new LinearLayout.LayoutParams(0,-2,1));
        addView(actions);
        TextView hint=new TextView(activity); hint.setText("首次赠送200点券；购买增加背包，游戏中点击使用。准备后不可购买。"); hint.setTextColor(0xff555555); addView(hint);
        ListView list=new ListView(activity);
        adapter=new CatalogAdapter(); list.setAdapter(adapter);
        addView(list,new LinearLayout.LayoutParams(-1,0,1));
        refresh();
    }
    public boolean isBusy() { return busy; }
    public void onAvailabilityChanged(Runnable callback) { availability=callback; }
    public void setPurchasingEnabled(boolean enabled) { this.enabled=enabled; adapter.notifyDataSetChanged(); }
    public void dispose() { disposed=true; if(ad!=null) ad.dismiss(); }
    public void foreground(boolean active) { if(ad!=null) ad.foreground(active); }
    private boolean alive() { return !disposed && !activity.isFinishing() && !activity.isDestroyed(); }
    private void busy(boolean value) { busy=value; adapter.notifyDataSetChanged(); availability.run(); }
    // 先获取服务端商品目录，再查本人账户；最终把 JSON 的余额和库存交给界面适配器。
    public void refresh() {
        balance.setText("正在连接商城…");
        api.items((data,error) -> {
            if(!alive()) return;
            if(error!=null) { balance.setText(error.getMessage()); return; }
            adapter.items.clear();
            JSONArray items=data.optJSONArray("items");
            if(items!=null) for(int i=0;i<items.length();i++) adapter.items.add(items.optJSONObject(i));
            api.account((account,failure) -> {
                if(!alive()) return;
                if(failure!=null) balance.setText(failure.getMessage()); else showAccount(account);
            });
        });
    }
    private void showAccount(JSONObject data) {
        balance.setText("点券余额："+data.optInt("coins")+"　（初始赠送200）");
        adapter.inventory=data.optJSONObject("inventory"); adapter.notifyDataSetChanged();
        // 页面显示的是服务端响应中的库存；不是通过本地点按钮计数来决定真实余额和背包。
    }
    // 请求前保存 UUID；网络结果不确定时，下次继续使用同一编号。
    // 服务器凭 receipts 去重；成功或明确业务失败才删除编号，主动再买才生成新编号。
    private void buy(JSONObject item) {
        if(!enabled || busy) return;
        String id=item.optString("id");
        String key="purchase_"+api.host+":"+api.port+"_"+id;
        String request=ShopSettings.prefs(activity).getString(key,null);
        if(request==null) {
            request=UUID.randomUUID().toString();
            ShopSettings.prefs(activity).edit().putString(key,request).commit();
            // 先保存 request 再发请求；即使服务端成功后响应丢失，重试仍能使用这个编号，避免当成新购买。
        }
        busy(true);
        performPurchase(id,request,key);
    }
    // 可重试错误可能发生在服务端提交之后，重试不能换 request；alive 防止更新销毁页面。
    private void performPurchase(String item,String request,String key) {
        api.purchase(item,request,(data,error) -> {
            if(error==null || !error.retryable) ShopSettings.prefs(activity).edit().remove(key).commit();
            if(!alive()) return;
            if(error==null) {
                busy(false); showAccount(data);
                Toast.makeText(activity,"购买成功",Toast.LENGTH_SHORT).show();
            } else if(error.retryable) {
                new AlertDialog.Builder(activity).setMessage(error.getMessage()+"。重试会使用原请求编号，不会重复扣款。")
                        .setPositiveButton("重试",(dialog,which) -> performPurchase(item,request,key))
                        .setNegativeButton("稍后重试",(dialog,which) -> { busy(false); refresh(); })
                        .setCancelable(false).show();
            } else { busy(false); Toast.makeText(activity,error.getMessage(),Toast.LENGTH_LONG).show(); }
        });
    }
    // 列表只显示服务端商品和库存；ViewHolder 复用行视图，购买按钮转回 buy 发起网络操作。
    private final class CatalogAdapter extends BaseAdapter {
        final List<JSONObject> items=new ArrayList<>();
        JSONObject inventory;
        public int getCount() { return items.size(); }
        public JSONObject getItem(int p) { return items.get(p); }
        public long getItemId(int p) { return p; }
        public View getView(int position,View recycled,ViewGroup parent) {
            Holder holder;
            if(recycled==null) {
                LinearLayout row=new LinearLayout(activity); row.setPadding(8,10,8,10); row.setGravity(Gravity.CENTER_VERTICAL);
                holder=new Holder(); holder.icon=new ImageView(activity); row.addView(holder.icon,new LinearLayout.LayoutParams(88,88));
                holder.text=new TextView(activity); holder.text.setTextColor(0xff222222); row.addView(holder.text,new LinearLayout.LayoutParams(0,-2,1));
                holder.buy=new Button(activity); holder.buy.setText("购买"); row.addView(holder.buy); row.setTag(holder); recycled=row;
            } else holder=(Holder)recycled.getTag();
            JSONObject item=getItem(position); String id=item.optString("id");
            holder.text.setText(item.optString("name")+"　"+item.optInt("price")+"点券\n已有："+(inventory==null?0:inventory.optInt(id))+"\n"+item.optString("description"));
            holder.icon.setImageResource(PropLabels.icon(id));
            holder.buy.setEnabled(enabled && !busy && inventory!=null);
            holder.buy.setOnClickListener(view -> buy(item));
            return recycled;
        }
    }
    private static final class Holder { ImageView icon; TextView text; Button buy; }
}
