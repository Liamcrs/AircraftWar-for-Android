package edu.hitsz.server;

import edu.hitsz.server.shop.*;
import com.google.gson.*;
import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.sql.*;
import java.util.*;
import java.util.concurrent.*;

/** Real HTTP and SQLite checks without a framework or mock storage. */
public final class ShopChecks {
    private static int checks;
    private static void check(boolean value,String message) { if(!value) throw new AssertionError(message); checks++; }
    private static String id() { return UUID.randomUUID().toString(); }
    private static int quantity(Map<String,Object> account,String item) { return ((Number)((Map<?,?>)account.get("inventory")).get(item)).intValue(); }
    public static void main(String[] args) throws Exception {
    // 这里用临时数据库和真实 HTTP 检查首次赠送、账户隔离、重复请求、回滚及持久化；观察输入与断言即可理解规则。
        Path path=Files.createTempDirectory("aircraft-shop-check-").resolve("shop.db");
        String a=id(),b=id(),purchase=id();
        try(ShopStore store=new ShopStore(path)) {
            check(store.getAccount(a).get("coins").equals(200),"New player gets 200");
            check(store.getAccount(a).get("coins").equals(200),"Reopening account does not grant again");
            check(ShopStore.ITEMS.size()==5,"All five props offered");
            for(ShopStore.Item item:ShopStore.ITEMS) store.purchase(a,id(),item.id);
            check(store.getAccount(a).get("coins").equals(10),"Server prices sum to 190");
            for(ShopStore.Item item:ShopStore.ITEMS) check(quantity(store.getAccount(a),item.id)==1,"Bought "+item.id);
            check(store.getAccount(b).get("coins").equals(200) && quantity(store.getAccount(b),"Blood")==0,"Players isolated");
            try { store.purchase(a,id(),"Blood"); throw new AssertionError("Insufficient balance accepted"); }
            catch(ShopStore.Failure failure) { check(failure.status==409,"Insufficient funds rejected"); }
            store.purchase(b,purchase,"Bomb"); store.purchase(b,purchase,"Bomb");
            check(store.getAccount(b).get("coins").equals(150) && quantity(store.getAccount(b),"Bomb")==1,"Retry purchase charged once");
            try { store.purchase(b,purchase,"Blood"); throw new AssertionError("Reused ID accepted"); }
            catch(ShopStore.Failure failure) { check(failure.status==409,"Request ID payload is immutable"); }
            String use=id();
            store.use(b,use,"Bomb","reserve"); store.use(b,use,"Bomb","reserve");
            check(quantity(store.getAccount(b),"Bomb")==0,"Use reserve deducted once");
            store.use(b,use,"Bomb","cancel"); store.use(b,use,"Bomb","cancel");
            check(quantity(store.getAccount(b),"Bomb")==1,"Cancelled use refunded once");
            check(store.use(b,use,"Bomb","reserve").get("useState").equals("CANCELLED"),"Cancelled ID cannot reserve again");
            String committed=id();
            store.use(b,committed,"Bomb","reserve"); store.use(b,committed,"Bomb","commit"); store.use(b,committed,"Bomb","cancel");
            check(quantity(store.getAccount(b),"Bomb")==0,"Applied use cannot be refunded");
            String cancelledFirst=id(); store.use(b,cancelledFirst,"Blood","cancel");
            check(store.use(b,cancelledFirst,"Blood","reserve").get("useState").equals("CANCELLED"),"Cancel before delayed reserve is safe");

            String concurrent=id(),request=id(); store.getAccount(concurrent);
            ExecutorService pool=Executors.newFixedThreadPool(8);
            try {
                List<Future<?>> futures=new ArrayList<>();
                for(int i=0;i<20;i++) futures.add(pool.submit(() -> store.purchase(concurrent,request,"Freeze")));
                for(Future<?> future:futures) future.get();
                check(store.getAccount(concurrent).get("coins").equals(160) && quantity(store.getAccount(concurrent),"Freeze")==1,"Concurrent duplicate requests charge once");
            } finally { pool.shutdownNow(); }

            String rollback=id(); store.getAccount(rollback);
            try(Connection db=DriverManager.getConnection("jdbc:sqlite:"+path); Statement s=db.createStatement()) {
                s.execute("CREATE TRIGGER fail_purchase BEFORE INSERT ON receipts WHEN NEW.player='"+rollback+"' BEGIN SELECT RAISE(ABORT,'test'); END");
            }
            try { store.purchase(rollback,id(),"Bullet"); throw new AssertionError("Expected SQL failure"); }
            catch(ShopStore.Failure expected) { check(store.getAccount(rollback).get("coins").equals(200) && quantity(store.getAccount(rollback),"Bullet")==0,"SQL failure rolls back debit and stock"); }
            try(ShopHttpServer http=new ShopHttpServer("127.0.0.1",0,store)) {
                http.start();
                HttpClient client=HttpClient.newHttpClient();
                String base="http://127.0.0.1:"+http.port()+"/api/shop/";
                HttpResponse<String> catalog=client.send(HttpRequest.newBuilder(URI.create(base+"items")).GET().build(),HttpResponse.BodyHandlers.ofString());
                check(catalog.statusCode()==200 && JsonParser.parseString(catalog.body()).getAsJsonObject().getAsJsonArray("items").size()==5,"GET catalog over real HTTP");
                String httpPlayer=id(),req=id();
                String body="{\"player\":\""+httpPlayer+"\",\"requestId\":\""+req+"\",\"item\":\"BulletPlus\",\"price\":0}";
                HttpRequest buy=HttpRequest.newBuilder(URI.create(base+"purchase")).POST(HttpRequest.BodyPublishers.ofString(body)).build();
                HttpResponse<String> response=client.send(buy,HttpResponse.BodyHandlers.ofString());
                check(response.statusCode()==200 && JsonParser.parseString(response.body()).getAsJsonObject().get("coins").getAsInt()==150,"Server ignores client price");
                client.send(buy,HttpResponse.BodyHandlers.ofString());
                check(quantity(store.getAccount(httpPlayer),"BulletPlus")==1,"HTTP retry does not duplicate stock");
                HttpResponse<String> malformed=client.send(HttpRequest.newBuilder(URI.create(base+"purchase")).POST(HttpRequest.BodyPublishers.ofString("null")).build(),HttpResponse.BodyHandlers.ofString());
                check(malformed.statusCode()==400,"Malformed JSON rejected");
                HttpResponse<String> earn=client.send(HttpRequest.newBuilder(URI.create(base+"earn")).POST(HttpRequest.BodyPublishers.ofString("{}")).build(),HttpResponse.BodyHandlers.ofString());
                check(earn.statusCode()==404,"Coin earning is not implemented");
            }
        }
        try(ShopStore reopened=new ShopStore(path)) {
            check(reopened.getAccount(a).get("coins").equals(10) && quantity(reopened.getAccount(a),"Freeze")==1,"Data survives server restart");
            check(reopened.getAccount(b).get("coins").equals(150),"Balance persists without new gift");
        }
        System.out.println("PASS: "+checks+" shop HTTP/SQLite checks");
    }
}
