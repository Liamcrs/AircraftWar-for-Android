package edu.hitsz.rank;

import java.util.List;

public interface RankDao extends AutoCloseable {
    List<RankRecord> findAll();

    void insert(RankRecord record);

    void delete(String id);

    @Override default void close() { }
}
