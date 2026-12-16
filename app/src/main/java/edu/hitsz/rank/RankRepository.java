package edu.hitsz.rank;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.function.Function;


public final class RankRepository {
    /** 单线程执行器：所有排行榜读写按顺序执行，避免并发写冲突。 */
    private static final ExecutorService IO = Executors.newSingleThreadExecutor();

    /** 主线程 Handler，用于把结果切回 UI 线程。 */
    private final Handler main = new Handler(Looper.getMainLooper());

    /** 使用 Application Context，避免持有 Activity 造成内存泄漏。 */
    private final Context context;

    public RankRepository(Context context) {
        this.context = context.getApplicationContext();
    }

    public void load(Consumer<List<RankRecord>> success, Consumer<RuntimeException> failure) {
        submit(RankDao::findAll, success, failure);
    }

    public void save(RankRecord record, Runnable success, Consumer<RuntimeException> failure) {
        submit(dao -> {
            dao.insert(record);
            return true;
        }, ignored -> success.run(), failure);
    }

    public void delete(String id, Consumer<List<RankRecord>> success, Consumer<RuntimeException> failure) {
        submit(dao -> {
            dao.delete(id);
            return dao.findAll();
        }, success, failure);
    }


    private RankDao openDao() {
        return new SQLiteRankDao(context);
    }

    private <T> void submit(Function<RankDao, T> operation, Consumer<T> success,
                            Consumer<RuntimeException> failure) {
       // 在 IO 线程打开 DAO、执行操作、try-with-resources 关闭
        IO.execute(() -> {
            try (RankDao dao = openDao()) {
                T result = operation.apply(dao);
                main.post(() -> success.accept(result));
            } catch (RuntimeException error) {
                Log.e("RankStorage", "Leaderboard operation failed", error);
                main.post(() -> failure.accept(error));
            }
        });
    }
}
