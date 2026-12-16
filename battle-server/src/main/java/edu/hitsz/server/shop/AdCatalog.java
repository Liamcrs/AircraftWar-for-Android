package edu.hitsz.server.shop;

import com.google.gson.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.ThreadLocalRandom;

/** Explicit bundled MP4 catalog; only known resource names can be served. */
// 从服务端 resources/ads/catalog.json 读取文件名与时长。
// random 为新任务随机选视频，可重复选中；find 限制只提供目录内的文件。
public final class AdCatalog {
    public static final class Video { public String id,file; public int durationMs; }
    private final List<Video> videos;
    public AdCatalog() {
        try(InputStream in=AdCatalog.class.getResourceAsStream("/ads/catalog.json")) {
            if(in==null) { videos=List.of(); return; }
            videos=List.of(new Gson().fromJson(new InputStreamReader(in,StandardCharsets.UTF_8),Video[].class));
        } catch(IOException failure) { throw new IllegalStateException(failure); }
    }
    public Video random() {
        if(videos.isEmpty()) throw new ShopStore.Failure(503,"广告暂不可用");
        return videos.get(ThreadLocalRandom.current().nextInt(videos.size()));
        // 随机不保证不重复；新任务可以连续抽到同一条，重试同一任务则由 ShopStore 返回之前保存的视频。
    }
    public Video find(String filename) {
        return videos.stream().filter(v -> v.file.equals(filename)).findFirst()
                .orElseThrow(() -> new ShopStore.Failure(404,"视频不存在"));
    }
}
