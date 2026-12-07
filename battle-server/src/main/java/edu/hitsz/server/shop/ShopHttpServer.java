package edu.hitsz.server.shop;

import com.google.gson.*;
import com.sun.net.httpserver.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;

/** Course-sized HTTP/JSON API; balances, prices and stock decisions stay on the server. */
public final class ShopHttpServer implements AutoCloseable {
    private final HttpServer server;
    private final ExecutorService workers=Executors.newFixedThreadPool(4);
    private final ShopStore store;
    private final Gson json=new Gson();
    public ShopHttpServer(String host,int port,ShopStore store) throws IOException {
        this.store=store;
        server=HttpServer.create(new InetSocketAddress(host,port),32);
        server.createContext("/api/shop/",this::handle);
        server.setExecutor(workers);
    }
    public void start() { server.start(); System.out.println("Shop HTTP listening on "+server.getAddress()); }
    public int port() { return server.getAddress().getPort(); }
    private void handle(HttpExchange exchange) throws IOException {
        try {
            String path=exchange.getRequestURI().getPath(),method=exchange.getRequestMethod();
            Object response;
            if(path.equals("/api/shop/items") && method.equals("GET")) response=Map.of("items",ShopStore.ITEMS,"initialCoins",ShopStore.INITIAL_COINS);
            else if(path.equals("/api/shop/account") && method.equals("GET")) {
                String query=exchange.getRequestURI().getRawQuery();
                if(query==null || !query.startsWith("player=")) throw new ShopStore.Failure(400,"缺少玩家编号");
                response=store.getAccount(URLDecoder.decode(query.substring(7),StandardCharsets.UTF_8));
            } else if(method.equals("POST") && (path.equals("/api/shop/purchase") || path.equals("/api/shop/use"))) {
                byte[] bytes=exchange.getRequestBody().readNBytes(4097);
                if(bytes.length>4096) throw new ShopStore.Failure(413,"请求过长");
                JsonObject body=JsonParser.parseString(new String(bytes,StandardCharsets.UTF_8)).getAsJsonObject();
                String player=string(body,"player"),request=string(body,"requestId"),item=string(body,"item");
                response=path.endsWith("purchase") ? store.purchase(player,request,item)
                        : store.use(player,request,item,string(body,"action"));
            } else throw new ShopStore.Failure(404,"接口不存在");
            reply(exchange,200,response);
        } catch(ShopStore.Failure failure) { reply(exchange,failure.status,Map.of("error",failure.getMessage())); }
        catch(JsonParseException | IllegalStateException | IllegalArgumentException failure) { reply(exchange,400,Map.of("error","请求格式错误")); }
        catch(RuntimeException failure) { reply(exchange,500,Map.of("error","商城服务异常")); }
        finally { exchange.close(); }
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
