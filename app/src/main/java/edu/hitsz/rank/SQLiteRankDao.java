package edu.hitsz.rank;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteException;
import java.util.ArrayList;
import java.util.List;


public final class SQLiteRankDao implements RankDao {
    /** 文件迁移标记的 key，写入 rank_meta 表。 */
    private static final String FILE_MIGRATION = "file_rank_v1";

    private final RankDbHelper helper;
    private final SQLiteDatabase db;

    public SQLiteRankDao(Context context) {
        helper = new RankDbHelper(context);
        try {
            // 打开可读写数据库，并尝试把旧文件数据迁移进来
            db = helper.getWritableDatabase();
            migrateFile(context);
        } catch (RuntimeException failure) {
            helper.close();
            throw new RankStorageException("Cannot open leaderboard database", failure);
        }
    }

    @Override public List<RankRecord> findAll() {
        List<RankRecord> records = new ArrayList<>();

        // 排序直接交给 SQLite：分数降序、同分按时间升序、最后按 ID 保证稳定
        try (Cursor cursor = db.query("rank", new String[] {"_id", "name", "score", "created_at"},
                null, null, null, null, "score DESC, created_at ASC, _id ASC")) {
            while (cursor.moveToNext()) {
                records.add(new RankRecord(cursor.getString(0),
                        cursor.getString(1), cursor.getInt(2), cursor.getLong(3)));
            }
            return records;
        } catch (RuntimeException failure) {
            throw new RankStorageException("Cannot read leaderboard database", failure);
        }
    }

    @Override public void insert(RankRecord record) {
        try {
            insertRecord(record);
        } catch (SQLiteException failure) {
            throw new RankStorageException("Cannot save leaderboard record", failure);
        }
    }

    private void insertRecord(RankRecord record) {
        ContentValues values = new ContentValues();
        values.put("_id", record.id);
        values.put("name", record.name);
        values.put("score", record.score);
        values.put("created_at", record.createdAt);

        // 主键冲突时忽略，保证同一局重复保存不会插入第二行
        long result = db.insertWithOnConflict("rank", null, values, SQLiteDatabase.CONFLICT_IGNORE);

        // 返回 -1 时可能是主键冲突，也可能真的插入失败，需要再查一次确认
        if (result == -1) {
            try (Cursor existing = db.query("rank", new String[] {"_id"}, "_id=?",
                    new String[] {record.id}, null, null, null)) {
                if (!existing.moveToFirst()) throw new SQLiteException("Rank insertion failed");
            }
        }
    }

    @Override public void delete(String id) {
        try {
            // 使用占位参数，避免 SQL 注入
            db.delete("rank", "_id=?", new String[] {id});
        } catch (SQLiteException failure) {
            throw new RankStorageException("Cannot delete leaderboard record", failure);
        }
    }

    /**
     * 把旧版文件存储 rank.json 中的数据迁移到 SQLite。
     *
     * <p>迁移标记与导入记录在同一个事务中提交，
     */
    private void migrateFile(Context context) {
        db.beginTransaction();
        try {
            boolean migrated;
            try (Cursor cursor = db.query("rank_meta", new String[] {"value"}, "key=?",
                    new String[] {FILE_MIGRATION}, null, null, null)) {
                migrated = cursor.moveToFirst();
            }

            if (!migrated) {
                // 读取旧文件中的全部记录，逐条导入数据库
                for (RankRecord record : new FileRankDao(context).findAll()) {
                    insertRecord(record);
                }

                // 写入迁移完成标记，后续启动不再重复导入
                ContentValues marker = new ContentValues();
                marker.put("key", FILE_MIGRATION);
                marker.put("value", "complete");
                db.insertOrThrow("rank_meta", null, marker);
            }

            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    @Override public void close() {
        helper.close();
    }
}
