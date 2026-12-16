package edu.hitsz.shop;

import android.os.Handler;
import android.os.Looper;
import org.json.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;

/** Native HTTP requests off the UI thread, with JSON results posted to the main thread. */
// 先跟 account 查询，再跟 purchase/use，最后跟广告接口。
// Android 使用 HttpURLConnection 和 org.json；服务端对应 ShopHttpServer 与 Gson。
public final class ShopApi {
    private static final ExecutorService IO=Executors.newFixedThreadPool(3);
    private final Handler main=new Handler(Looper.getMainLooper());
    public final String host,player;
    public final int port;
    public static final class Error extends Exception {
        public final boolean retryable;
        Error(String message,boolean retryable) { super(message); this.retryable=retryable; }
    }
    public interface Callback { void done(JSONObject data,Error error); }
    public ShopApi(String host,int port,String player) { this.host=host; this.port=port; this.player=player; }
    public void account(Callback callback) { request("GET","account?player="+player,null,callback); }
    public void items(Callback callback) { request("GET","items",null,callback); }
    public void purchase(String item,String request,Callback callback) { mutation("purchase",item,request,null,callback); }
    public void use(String item,String request,String action,Callback callback) { mutation("use",item,request,action,callback); }
    public void startAd(String request,String kind,String round,Callback callback) {
        try { request("POST","ad/start",new JSONObject().put("player",player).put("requestId",request).put("kind",kind).put("round",round),callback); }
        catch(JSONException error) { throw new IllegalArgumentException(error); }
    }
    public void completeAd(String token,Callback callback) {
        try { request("POST","ad/complete",new JSONObject().put("player",player).put("token",token),callback); }
        catch(JSONException error) { throw new IllegalArgumentException(error); }
    }
    // player 标识账户，requestId 标识一次操作，item 是道具 ID；价格由服务端查询。
    private void mutation(String path,String item,String request,String action,Callback callback) {
        try {
            JSONObject body=new JSONObject().put("player",player).put("requestId",request).put("item",item);
            if(action!=null) body.put("action",action);
            request("POST",path,body,callback);
        } catch(JSONException error) { throw new IllegalArgumentException(error); }
    }
    // IO 线程池负责连接、读写、JSON 解析；最后 main.post 把结果回调交给主线程。
    // 超时/服务端错误允许重试；调用方须沿用原请求编号，因为请求可能已经执行成功。
    private void request(String method,String path,JSONObject body,Callback callback) {
        IO.execute(() -> {
            HttpURLConnection connection=null;
            JSONObject data=null;
            Error error=null;
            try {
                URL url=new URL("http",host,port,"/api/shop/"+path);
                // 商城是查询/修改后返回结果，使用 HTTP 请求响应；比分需要服务器随时推送，使用 Socket 长连接。
                connection=(HttpURLConnection) url.openConnection();
                connection.setConnectTimeout(5000); connection.setReadTimeout(5000);
                connection.setRequestMethod(method);
                connection.setInstanceFollowRedirects(false);
                if(body!=null) {
                    connection.setDoOutput(true);
                    connection.setRequestProperty("Content-Type","application/json; charset=utf-8");
                    byte[] bytes=body.toString().getBytes(StandardCharsets.UTF_8);
                    connection.setFixedLengthStreamingMode(bytes.length);
                    try(OutputStream out=connection.getOutputStream()) { out.write(bytes); }
                }
                int status=connection.getResponseCode();
                InputStream stream=status>=200 && status<300 ? connection.getInputStream() : connection.getErrorStream();
                if(stream==null) throw new IOException("Empty response");
                try(InputStream in=stream; ByteArrayOutputStream buffer=new ByteArrayOutputStream()) {
                    byte[] chunk=new byte[2048]; int count;
                    while((count=in.read(chunk))!=-1) {
                        if(buffer.size()+count>65536) throw new IOException("Response too large");
                        buffer.write(chunk,0,count);
                    }
                    data=new JSONObject(buffer.toString("UTF-8"));
                }
                if(status<200 || status>=300) { error=new Error(data.optString("error","请求失败"),status>=500); data=null; }
            } catch(IOException | JSONException failure) { error=new Error("商城连接失败，请检查地址、端口和服务端后重试",true); }
            finally { if(connection!=null) connection.disconnect(); }
            JSONObject result=data; Error failure=error;
            // 此回调已在主线程，页面可更新 TextView；游戏世界的修改仍应交给游戏线程。
            main.post(() -> callback.done(result,failure));
        });
    }
}
