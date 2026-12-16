package edu.hitsz.server;

import edu.hitsz.server.shop.*;
import edu.hitsz.network.BattleProtocol;
import java.io.*;
import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.sql.*;
import java.util.*;

/** Reward task idempotence, MP4 ranges and server-authorized one-per-round revival. */
public final class AdChecks {
    private static int checks;
    private static void check(boolean value,String message) { if(!value) throw new AssertionError(message); checks++; }
    private static String id() { return UUID.randomUUID().toString(); }
    private static final class Peer implements AutoCloseable {
        Socket socket; BufferedReader reader; BufferedWriter writer; String round;
        Peer(int port,String player) throws Exception {
            socket=new Socket("127.0.0.1",port); socket.setSoTimeout(2000);
            reader=new BufferedReader(new InputStreamReader(socket.getInputStream(),StandardCharsets.UTF_8));
            writer=new BufferedWriter(new OutputStreamWriter(socket.getOutputStream(),StandardCharsets.UTF_8)); send("JOIN\tEASY\t"+player);
        }
        void send(String line) throws Exception { writer.write(line+"\n"); writer.flush(); }
        String until(String prefix) throws Exception {
            for(int i=0;i<40;i++) { String line=BattleProtocol.readLine(reader); if(line==null) throw new AssertionError("EOF "+prefix);
                if(line.startsWith("ROUND\t")) round=line.substring(6);
                if(line.equals(prefix) || line.startsWith(prefix+"\t")) return line;
            } throw new AssertionError(prefix);
        }
        public void close() throws Exception { socket.close(); }
    }
    private static String grant(ShopStore store,Path path,String player,String kind,String round) throws Exception {
        Map<String,Object> task=store.startAd(player,id(),kind,round,"ad-1.mp4",1000);
        String token=(String)task.get("token");
        try(Connection db=DriverManager.getConnection("jdbc:sqlite:"+path); PreparedStatement s=db.prepareStatement("UPDATE ad_tasks SET started=started-2000 WHERE token=?")) { s.setString(1,token); s.executeUpdate(); }
        store.completeAd(player,token); return token;
    }
    public static void main(String[] args) throws Exception {
    // 这里检查任务去重、提前领奖拒绝、凭证绑定、一次消费和联机等待复活；时间通过测试数据调整，不需真的播放视频。
        Path path=Files.createTempDirectory("ad-check-").resolve("shop.db"); String player=id(),other=id(); String saved;
        try(ShopStore store=new ShopStore(path)) {
            String request=id(); Map<String,Object> task=store.startAd(player,request,"coins","","ad-1.mp4",1000);
            saved=(String)task.get("token");
            check(saved.equals(store.startAd(player,request,"coins","","ad-2.mp4",5000).get("token")),"Start retry returns same task");
            try { store.completeAd(player,saved); throw new AssertionError("Early reward"); } catch(ShopStore.Failure e) { check(e.status==409,"Cannot claim before duration"); }
            check(store.getAccount(player).get("coins").equals(200),"Abandoned task earns nothing");
            try { store.completeAd(other,saved); throw new AssertionError("Other player claimed"); } catch(ShopStore.Failure e) { check(e.status==404,"Task bound to player"); }
            try(Connection db=DriverManager.getConnection("jdbc:sqlite:"+path); Statement s=db.createStatement()) { s.execute("UPDATE ad_tasks SET started=started-2000"); }
            store.completeAd(player,saved); store.completeAd(player,saved);
            check(store.getAccount(player).get("coins").equals(400),"Complete retry grants only 200 once");
            for(int i=0;i<5;i++) grant(store,path,player,"coins","");
            check(store.getAccount(player).get("coins").equals(1400),"No count cap on new completed tasks");
            String round=id(),revive=grant(store,path,player,"revive",round);
            check(store.getAccount(player).get("coins").equals(1400),"Revive ad does not award coins");
            check(!store.consumeRevive(other,round,revive) && !store.consumeRevive(player,id(),revive),"Revive token bound to player and round");
            check(store.consumeRevive(player,round,revive) && !store.consumeRevive(player,round,revive),"Revive token usable once");
            try(ShopHttpServer http=new ShopHttpServer("127.0.0.1",0,store)) {
                http.start(); HttpClient client=HttpClient.newHttpClient();
                URI uri=URI.create("http://127.0.0.1:"+http.port()+"/api/shop/video/ad-1.mp4");
                HttpResponse<byte[]> response=client.send(HttpRequest.newBuilder(uri).header("Range","bytes=0-31").GET().build(),HttpResponse.BodyHandlers.ofByteArray());
                check(response.statusCode()==206 && response.body().length==32 && response.headers().firstValue("Content-Range").isPresent(),"MP4 range streaming");
                HttpResponse<byte[]> unknown=client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+http.port()+"/api/shop/video/../secret")).GET().build(),HttpResponse.BodyHandlers.ofByteArray());
                check(unknown.statusCode()==404,"Only catalog MP4 paths served");
            }
            Set<String> selected=new HashSet<>(); AdCatalog catalog=new AdCatalog();
            for(int i=0;i<100;i++) selected.add(catalog.random().file);
            check(selected.size()==5,"Random catalog includes all five supplied videos");
            try(BattleServer server=new BattleServer("127.0.0.1",0,store)) {
                Thread worker=new Thread(()->{try {server.serve();} catch(IOException ignored) {}}); worker.start();
                try(Peer a=new Peer(server.port(),player); Peer b=new Peer(server.port(),other)) {
                    String assignment=a.until("MATCH"); b.until("MATCH"); a.send("READY"); b.send("READY"); a.until("START"); b.until("START");
                    check(a.round.equals(b.round),"Both share revival round ID");
                    a.send("HOLD\t300"); b.send("HOLD\t200");
                    for(Peer peer:List.of(a,b)) while(!peer.until("PENDING").equals("PENDING\t1\t1")) { }
                    a.send("REVIVE\t"+id()); check(a.until("REVIVE_DENIED").equals("REVIVE_DENIED"),"Unwatched revive refused");
                    String token=grant(store,path,player,"revive",a.round);
                    a.send("REVIVE\t"+token); check(a.until("REVIVED").equals("REVIVED"),"Watched ad authorizes revival while both pending");
                    a.send("REVIVE\t"+token); check(a.until("REVIVED").equals("REVIVED"),"ACK retry does not consume second revival");
                    a.send("UPDATE\t350\t0"); b.send("GIVEUP");
                    a.send("UPDATE\t400\t1");
                    String ra=a.until("RESULT"),rb=b.until("RESULT");
                    String expected=assignment.equals("MATCH\t1")?"RESULT\t400\t200\t1":"RESULT\t200\t400\t2";
                    check(ra.equals(expected) && rb.equals(ra),"One revived and other declined then both settle final scores: "+ra+" / "+rb);
                } finally {server.close(); worker.join(2000);}
            }
        }
        try(ShopStore store=new ShopStore(path)) { store.completeAd(player,saved); check(store.getAccount(player).get("coins").equals(1400),"Reward receipt persists across restart"); }
        System.out.println("PASS: "+checks+" video reward and revival checks");
    }
}
