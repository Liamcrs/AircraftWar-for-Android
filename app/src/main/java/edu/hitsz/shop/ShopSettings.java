package edu.hitsz.shop;

import android.content.Context;
import android.content.SharedPreferences;
import java.util.UUID;

/** One device = one course-demo player. No registration or payment system. */
// 本地只保存 UUID、地址和待处理请求；真实余额/背包在服务端。
public final class ShopSettings {
    private ShopSettings() { }
    public static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences("shop",Context.MODE_PRIVATE);
    }
    // 首次生成 UUID 后持久保存；单人、联机和广告都用它。它不同于本场玩家编号 1/2。
    // 没有账号登录；清除应用数据会失去这个身份，重新生成后服务端视为另一玩家。
    public static synchronized String player(Context context) {
        SharedPreferences p=prefs(context);
        String id=p.getString("player",null);
        if(id==null) { id=UUID.randomUUID().toString(); p.edit().putString("player",id).commit(); }
        // 只在没有本地身份时生成 UUID；重新打开应用继续读同一值，所以同一服务器能查回原背包。
        return id;
    }
    public static String host(Context context) { return prefs(context).getString("host","10.0.2.2"); }
    public static int port(Context context) { return prefs(context).getInt("port",8080); }
    public static void server(Context context,String host,int port) {
        prefs(context).edit().putString("host",host).putInt("port",port).apply();
    }
}
