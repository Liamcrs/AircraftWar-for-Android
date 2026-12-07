package edu.hitsz.shop;

import android.os.Handler;
import android.os.Looper;
import org.json.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;

/** Native HTTP requests off the UI thread, with JSON results posted to the main thread. */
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
    private void mutation(String path,String item,String request,String action,Callback callback) {
        try {
            JSONObject body=new JSONObject().put("player",player).put("requestId",request).put("item",item);
            if(action!=null) body.put("action",action);
            request("POST",path,body,callback);
        } catch(JSONException error) { throw new IllegalArgumentException(error); }
    }
    private void request(String method,String path,JSONObject body,Callback callback) {
        IO.execute(() -> {
            HttpURLConnection connection=null;
            JSONObject data=null;
            Error error=null;
            try {
                URL url=new URL("http",host,port,"/api/shop/"+path);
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
            main.post(() -> callback.done(result,failure));
        });
    }
}
