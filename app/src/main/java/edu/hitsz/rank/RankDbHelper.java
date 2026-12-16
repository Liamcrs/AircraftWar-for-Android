package edu.hitsz.rank;

import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteException;
import android.database.sqlite.SQLiteOpenHelper;

/**
 * 排行榜数据库的版本与建表管理。
 *
 * <p>数据库文件为应用私有目录下的 rank.db；
 * rank 表存成绩，rank_meta 表存迁移标记。
 */
public final class RankDbHelper extends SQLiteOpenHelper {
    public RankDbHelper(Context context) {
        super(context.getApplicationContext(), "rank.db", null, 1);
    }

    @Override public void onCreate(SQLiteDatabase db) {
        // 成绩表：_id 使用每局唯一 ID，name 允许重名
        db.execSQL("CREATE TABLE rank ("
                + "_id TEXT PRIMARY KEY NOT NULL, name TEXT NOT NULL,"
                + "score INTEGER NOT NULL CHECK(score >= 0),"
                + "created_at INTEGER NOT NULL CHECK(created_at >= 0))");

        // 排序索引，直接支撑 score DESC, created_at ASC, _id ASC 的查询
        db.execSQL("CREATE INDEX rank_order ON rank(score DESC, created_at ASC, _id ASC)");

        // 元数据表：当前用于记录 rank.json 是否已经迁移完成
        db.execSQL("CREATE TABLE rank_meta (key TEXT PRIMARY KEY NOT NULL, value TEXT NOT NULL)");
    }

    @Override public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        throw new SQLiteException("Unsupported rank schema upgrade: " + oldVersion + " -> " + newVersion);
    }
}
