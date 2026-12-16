package edu.hitsz.server.shop;

import com.google.gson.*;
import com.sun.net.httpserver.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;

/** Course-sized HTTP/JSON API; balances, prices and stock decisions stay on the server. */
// 解析路径/JSON→调用 ShopStore→JSON 响应，不在此直接写交易 SQL。
public final class ShopHttpServer implements AutoCloseable {
    private final HttpServer server;
    private final ExecutorService workers=Executors.newFixedThreadPool(4);
    private final ShopStore store;
    private final Gson json=new Gson();
    private final AdCatalog ads=new AdCatalog();
    public ShopHttpServer(String host,int port,ShopStore store) throws IOException {
        this.store=store;
        server=HttpServer.create(new InetSocketAddress(host,port),32);
        server.createContext("/api/shop/",this::handle);
        server.setExecutor(workers);
    }
    public void start() { server.start(); System.out.println("Shop HTTP listening on "+server.getAddress()); }
    public int port() { return server.getAddress().getPort(); }
    // GET 查询商品/账户；POST 修改购买、使用和广告任务；视频 GET/HEAD 走独立响应分支。
    // HTTP 工作线程可并发，真正的数据库操作由 ShopStore.transaction 同步保护。
    private void handle(HttpExchange exchange) throws IOException {
        try {
            String path=exchange.getRequestURI().getPath(),method=exchange.getRequestMethod();
            Object response;
            if(path.startsWith("/api/shop/video/") && (method.equals("GET") || method.equals("HEAD"))) {
                video(exchange,path.substring("/api/shop/video/".length())); return;
            }
            if(path.equals("/api/shop/items") && method.equals("GET")) response=Map.of("items",ShopStore.ITEMS,"initialCoins",ShopStore.INITIAL_COINS);
            else if(path.equals("/api/shop/account") && method.equals("GET")) {
                String query=exchange.getRequestURI().getRawQuery();
                if(query==null || !query.startsWith("player=")) throw new ShopStore.Failure(400,"缺少玩家编号");
                response=store.getAccount(URLDecoder.decode(query.substring(7),StandardCharsets.UTF_8));
            } else if(method.equals("POST") && (path.equals("/api/shop/purchase") || path.equals("/api/shop/use") || path.equals("/api/shop/ad/start") || path.equals("/api/shop/ad/complete"))) {
                byte[] bytes=exchange.getRequestBody().readNBytes(4097);
                if(bytes.length>4096) throw new ShopStore.Failure(413,"请求过长");
                JsonObject body=JsonParser.parseString(new String(bytes,StandardCharsets.UTF_8)).getAsJsonObject();
                String player=string(body,"player");
                if(path.endsWith("ad/start")) {
                    AdCatalog.Video video=ads.random();
                    response=store.startAd(player,string(body,"requestId"),string(body,"kind"),string(body,"round"),video.file,video.durationMs);
                } else if(path.endsWith("ad/complete")) response=store.completeAd(player,string(body,"token"));
                else {
                    String request=string(body,"requestId"),item=string(body,"item");
                    response=path.endsWith("purchase") ? store.purchase(player,request,item)
                            : store.use(player,request,item,string(body,"action"));
                }
            } else throw new ShopStore.Failure(404,"接口不存在");
            reply(exchange,200,response);
        } catch(ShopStore.Failure failure) { reply(exchange,failure.status,Map.of("error",failure.getMessage())); }
        catch(JsonParseException | IllegalStateException | IllegalArgumentException failure) { reply(exchange,400,Map.of("error","请求格式错误")); }
        catch(RuntimeException failure) { reply(exchange,500,Map.of("error","商城服务异常")); }
        finally { exchange.close(); }
    }
    // 先检查目录白名单，再读取资源；Range 允许播放器按字节请求。
    // 普通请求返回 200，合法部分请求返回 206，非法范围返回 416；HEAD 只返回响应头。
    private void video(HttpExchange ex,String filename) throws IOException {
        ads.find(filename);
        // MP4 seeking/VideoView preparation needs Content-Length and byte range support.
        byte[] bytes;
        try(InputStream in=AdCatalog.class.getResourceAsStream("/ads/"+filename)) {
            if(in==null) throw new ShopStore.Failure(404,"视频不存在");
            bytes=in.readAllBytes();
        }
        long start=0,end=bytes.length-1;
        String range=ex.getRequestHeaders().getFirst("Range");
        int code=200;
        if(range!=null) {
            if(!range.matches("bytes=[0-9]+-[0-9]*")) { ex.sendResponseHeaders(416,-1); return; }
            try {
                String[] values=range.substring(6).split("-",-1);
                start=Long.parseLong(values[0]); if(!values[1].isEmpty()) end=Math.min(end,Long.parseLong(values[1]));
            } catch(NumberFormatException error) { ex.sendResponseHeaders(416,-1); return; }
            if(start>end || start>=bytes.length) { ex.sendResponseHeaders(416,-1); return; }
            code=206; ex.getResponseHeaders().set("Content-Range","bytes "+start+"-"+end+"/"+bytes.length);
        }
        ex.getResponseHeaders().set("Content-Type","video/mp4");
        ex.getResponseHeaders().set("Accept-Ranges","bytes");
        int length=(int)(end-start+1);
        ex.getResponseHeaders().set("Content-Length",String.valueOf(length));
        ex.sendResponseHeaders(code,ex.getRequestMethod().equals("HEAD")?-1:length);
        if(!ex.getRequestMethod().equals("HEAD")) ex.getResponseBody().write(bytes,(int)start,length);
    }
    private static String string(JsonObject body,String name) {
        JsonElement value=body.get(name);
        if(value==null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString())
            throw new ShopStore.Failure(400,"缺少字段："+name);
        return value.getAsString();
    }
    private void reply(HttpExchange ex,int code,Object value) throws IOException {
        byte[] bytes=json.toJson(value).getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type","application/json; charset=utf-8");
        ex.sendResponseHeaders(code,bytes.length);
        ex.getResponseBody().write(bytes);
    }
    @Override public void close() { server.stop(0); workers.shutdownNow(); }
}
