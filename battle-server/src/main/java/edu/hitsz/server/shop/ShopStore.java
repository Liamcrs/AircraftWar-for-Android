package edu.hitsz.server.shop;

import java.nio.file.Path;
import java.sql.*;
import java.util.*;

/** Small SQLite DAO: each purchase/use and its request receipt share one transaction. */
public final class ShopStore implements AutoCloseable {
    public static final int INITIAL_COINS = 200;
    public static final class Item {
        public final String id, name, description;
        public final int price;
        Item(String id, String name, int price, String description) {
            this.id = id; this.name = name; this.price = price; this.description = description;
        }
    }
    public static final List<Item> ITEMS = List.of(
            new Item("Blood", "血包", 20, "恢复20点生命，不超过上限"),
            new Item("Bullet", "散射增强", 30, "三发散射，持续10秒"),
            new Item("BulletPlus", "环射增强", 50, "环向射击，持续10秒"),
            new Item("Bomb", "炸弹", 50, "对自己场景中的敌机和敌方子弹生效，沿用炸弹规则"),
            new Item("Freeze", "冰冻", 40, "冻结自己场景的敌机和敌方子弹，Boss免疫，持续时间沿用现有规则"));

    public static final class Failure extends RuntimeException {
        public final int status;
        public Failure(int status, String message) { super(message); this.status = status; }
    }
    private final Connection db;
    public ShopStore(Path path) throws SQLException {
        db = DriverManager.getConnection("jdbc:sqlite:" + path.toAbsolutePath());
        try (Statement s = db.createStatement()) {
            s.execute("PRAGMA foreign_keys=ON");
            s.execute("PRAGMA busy_timeout=5000");
            s.execute("CREATE TABLE IF NOT EXISTS accounts (player TEXT PRIMARY KEY, coins INTEGER NOT NULL CHECK(coins>=0))");
            s.execute("CREATE TABLE IF NOT EXISTS inventory (player TEXT NOT NULL REFERENCES accounts(player), item TEXT NOT NULL, quantity INTEGER NOT NULL CHECK(quantity>=0), PRIMARY KEY(player,item))");
            s.execute("CREATE TABLE IF NOT EXISTS receipts (player TEXT NOT NULL REFERENCES accounts(player), request TEXT NOT NULL, kind TEXT NOT NULL, item TEXT NOT NULL, state TEXT NOT NULL, PRIMARY KEY(player,request))");
        }
    }
    public static Item item(String id) {
        return ITEMS.stream().filter(item -> item.id.equals(id)).findFirst()
                .orElseThrow(() -> new Failure(400, "未知道具"));
    }
    private static void validId(String value) {
        if (value == null || !value.matches("[a-zA-Z0-9-]{16,64}")) throw new Failure(400, "玩家或请求编号不合法");
    }
    private interface Work<T> { T run() throws SQLException; }
    private synchronized <T> T transaction(Work<T> work) {
        try {
            db.setAutoCommit(false);
            try { T result = work.run(); db.commit(); return result; }
            catch (SQLException | RuntimeException error) { db.rollback(); throw error; }
            finally { db.setAutoCommit(true); }
        } catch (SQLException error) { throw new Failure(500, "商城存储失败，请重试"); }
    }
    private void account(String player) throws SQLException {
        validId(player);
        execute("INSERT OR IGNORE INTO accounts(player,coins) VALUES(?,?)", player, INITIAL_COINS);
    }
    private int execute(String sql, Object... args) throws SQLException {
        try (PreparedStatement s = db.prepareStatement(sql)) { bind(s,args); return s.executeUpdate(); }
    }
    private static void bind(PreparedStatement s, Object... args) throws SQLException {
        for (int i=0; i<args.length; i++) s.setObject(i+1,args[i]);
    }
    private Map<String,Object> snapshot(String player) throws SQLException {
        Map<String,Object> result = new LinkedHashMap<>();
        try (PreparedStatement s = db.prepareStatement("SELECT coins FROM accounts WHERE player=?")) {
            s.setString(1,player);
            try (ResultSet rows=s.executeQuery()) { rows.next(); result.put("coins",rows.getInt(1)); }
        }
        Map<String,Integer> inventory = new LinkedHashMap<>();
        for (Item item: ITEMS) inventory.put(item.id,0);
        try (PreparedStatement s=db.prepareStatement("SELECT item,quantity FROM inventory WHERE player=?")) {
            s.setString(1,player);
            try (ResultSet rows=s.executeQuery()) { while(rows.next()) inventory.put(rows.getString(1),rows.getInt(2)); }
        }
        result.put("inventory",inventory);
        return result;
    }
    public Map<String,Object> getAccount(String player) {
        return transaction(() -> { account(player); return snapshot(player); });
    }
    private String receipt(String player, String request, String kind, String item) throws SQLException {
        validId(request);
        try (PreparedStatement s=db.prepareStatement("SELECT kind,item,state FROM receipts WHERE player=? AND request=?")) {
            bind(s,player,request);
            try (ResultSet rows=s.executeQuery()) {
                if (!rows.next()) return null;
                if (!kind.equals(rows.getString(1)) || !item.equals(rows.getString(2)))
                    throw new Failure(409,"同一请求编号不能用于不同操作");
                return rows.getString(3);
            }
        }
    }
    public Map<String,Object> purchase(String player,String request,String id) {
        Item item=item(id);
        return transaction(() -> {
            account(player);
            if(receipt(player,request,"BUY",id)==null) {
                if(execute("UPDATE accounts SET coins=coins-? WHERE player=? AND coins>=?",item.price,player,item.price)!=1)
                    throw new Failure(409,"点券不足");
                execute("INSERT INTO inventory(player,item,quantity) VALUES(?,?,1) ON CONFLICT(player,item) DO UPDATE SET quantity=quantity+1",player,id);
                execute("INSERT INTO receipts VALUES(?,?,'BUY',?,'COMMITTED')",player,request,id);
            }
            return snapshot(player);
        });
    }
    /** Reserve stock, then commit after game-thread application; cancel returns unused stock once. */
    public Map<String,Object> use(String player,String request,String id,String action) {
        item(id);
        if(!List.of("reserve","commit","cancel").contains(action)) throw new Failure(400,"未知使用操作");
        return transaction(() -> {
            account(player);
            String state=receipt(player,request,"USE",id);
            if(state==null) {
                if(action.equals("commit")) throw new Failure(409,"道具尚未预留");
                if(action.equals("reserve")) {
                    if(execute("UPDATE inventory SET quantity=quantity-1 WHERE player=? AND item=? AND quantity>0",player,id)!=1)
                        throw new Failure(409,"道具数量不足");
                    state="RESERVED";
                } else state="CANCELLED";
                execute("INSERT INTO receipts VALUES(?,?,'USE',?,?)",player,request,id,state);
            }
            if(state.equals("RESERVED") && !action.equals("reserve")) {
                state=action.equals("commit") ? "COMMITTED" : "CANCELLED";
                if(action.equals("cancel")) execute("UPDATE inventory SET quantity=quantity+1 WHERE player=? AND item=?",player,id);
                execute("UPDATE receipts SET state=? WHERE player=? AND request=?",state,player,request);
            }
            Map<String,Object> result=snapshot(player);
            result.put("useState",state);
            return result;
        });
    }
    @Override public synchronized void close() throws SQLException { db.close(); }
}
