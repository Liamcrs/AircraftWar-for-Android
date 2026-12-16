package edu.hitsz.rank;

import android.content.Context;
import android.util.AtomicFile;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

public final class FileRankDao implements RankDao {
    /** 指向 files/rank.json，用 AtomicFile 包装，保证写入原子性 */
    private final AtomicFile file;

    public FileRankDao(Context context) {
        file = new AtomicFile(new File(context.getApplicationContext().getFilesDir(), "rank.json"));
    }

    @Override public List<RankRecord> findAll() {
        List<RankRecord> records = new ArrayList<>();

        // 文件不存在时直接返回空列表
        if (!file.getBaseFile().exists() && !new File(file.getBaseFile().getPath() + ".bak").exists()) {
            return records;
        }

        try {
            // 读取整个 JSON 数组，并反序列化为 RankRecord
            JSONArray array = new JSONArray(new String(file.readFully(), StandardCharsets.UTF_8));
            for (int i = 0; i < array.length(); i++) {
                JSONObject row = array.getJSONObject(i);
                records.add(new RankRecord(row.getString("id"), row.getString("name"),
                        row.getInt("score"), row.getLong("createdAt")));
            }

            // 按统一的排行榜规则排序
            records.sort(RankRecord.ORDER);
            return records;
        } catch (IOException | JSONException | IllegalArgumentException failure) {
            throw new RankStorageException("Cannot read rank file", failure);
        }
    }

    @Override public void insert(RankRecord record) {
        List<RankRecord> records = findAll();

        // 同一局 ID 已经存在时直接返回，保证重复保存不会产生两条记录
        for (RankRecord existing : records) {
            if (existing.id.equals(record.id)) return;
        }

        records.add(record);
        write(records);
    }

    @Override public void delete(String id) {
        List<RankRecord> records = findAll();

        // 只有真正删除了记录才需要重写文件
        if (records.removeIf(record -> record.id.equals(id))) {
            write(records);
        }
    }

    /** 把完整列表重新序列化为 JSON 并原子写入文件。 */
    private void write(List<RankRecord> records) {
        FileOutputStream stream = null;
        try {
            JSONArray array = new JSONArray();
            for (RankRecord record : records) {
                JSONObject row = new JSONObject();
                row.put("id", record.id);
                row.put("name", record.name);
                row.put("score", record.score);
                row.put("createdAt", record.createdAt);
                array.put(row);
            }

            // startWrite 会先写临时文件，finishWrite 成功后才替换正式文件
            stream = file.startWrite();
            stream.write(array.toString().getBytes(StandardCharsets.UTF_8));
            file.finishWrite(stream);
        } catch (IOException | JSONException failure) {
            // 写入失败时回滚，保留原来的 rank.json
            if (stream != null) file.failWrite(stream);
            throw new RankStorageException("Cannot save rank file", failure);
        }
    }
}
