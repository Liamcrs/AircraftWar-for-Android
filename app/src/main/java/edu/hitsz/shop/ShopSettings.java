package edu.hitsz.shop;

import android.content.Context;
import android.content.SharedPreferences;
import java.util.UUID;

/** One device = one course-demo player. No registration or payment system. */
public final class ShopSettings {
    private ShopSettings() { }
    public static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences("shop",Context.MODE_PRIVATE);
    }
    public static synchronized String player(Context context) {
        SharedPreferences p=prefs(context);
        String id=p.getString("player",null);
        if(id==null) { id=UUID.randomUUID().toString(); p.edit().putString("player",id).commit(); }
        return id;
    }
    public static String host(Context context) { return prefs(context).getString("host","10.0.2.2"); }
    public static int port(Context context) { return prefs(context).getInt("port",8080); }
    public static void server(Context context,String host,int port) {
        prefs(context).edit().putString("host",host).putInt("port",port).apply();
    }
}
