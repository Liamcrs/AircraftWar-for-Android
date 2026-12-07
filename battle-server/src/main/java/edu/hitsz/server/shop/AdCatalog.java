package edu.hitsz.server.shop;

import com.google.gson.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.ThreadLocalRandom;

/** Explicit bundled MP4 catalog; only known resource names can be served. */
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
    }
    public Video find(String filename) {
        return videos.stream().filter(v -> v.file.equals(filename)).findFirst()
                .orElseThrow(() -> new ShopStore.Failure(404,"视频不存在"));
    }
}
