package edu.hitsz.rank;

/**
 * 排行榜存储异常。
 * 文件或数据库读写失败时统一包装成该异常，交给页面提示用户。
 */
public final class RankStorageException extends RuntimeException {
    public RankStorageException(String message, Throwable cause) {
        super(message, cause);
    }
}
