package edu.hitsz.rank;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.TextView;
import android.widget.Button;
import edu.hitsz.aircraftwar.R;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;


public final class RankAdapter extends BaseAdapter {
    private final LayoutInflater inflater;

    private final List<RankRecord> rows = new ArrayList<>();

    private Consumer<RankRecord> deleteListener = record -> { };

    public RankAdapter(Context context) {
        inflater = LayoutInflater.from(context);
    }

    public void setOnDeleteListener(Consumer<RankRecord> listener) {
        deleteListener = listener;
    }

    @Override public int getCount() {
        return rows.size();
    }

    public void submitList(List<RankRecord> records) {
        // 清空旧数据、加入新数据，并通知列表刷新
        rows.clear();
        rows.addAll(records);
        notifyDataSetChanged();
    }

    @Override public RankRecord getItem(int position) {
        return rows.get(position);
    }

    @Override public long getItemId(int position) {
        return position;
    }

    @Override public View getView(int position, View convertView, ViewGroup parent) {
        ViewHolder holder;

        // 行视图复用：第一次创建时 inflate 并缓存控件，之后直接取缓存
        if (convertView == null) {
            convertView = inflater.inflate(R.layout.item_rank, parent, false);
            holder = new ViewHolder(convertView);
            convertView.setTag(holder);
        } else {
            holder = (ViewHolder) convertView.getTag();
        }

        // 绑定当前行的数据
        RankRecord row = getItem(position);
        holder.number.setText(String.valueOf(position + 1));
        holder.name.setText(row.name);
        holder.score.setText(String.valueOf(row.score));

        // 删除按钮绑定当前记录，保证复用行时删除的仍是这一行的记录
        holder.delete.setContentDescription(convertView.getContext().getString(
                R.string.rank_delete_description, row.name, row.score));
        holder.delete.setOnClickListener(view -> deleteListener.accept(row));

        // 第一名使用浅黄色背景高亮
        convertView.setBackgroundColor(position == 0 ? 0xfffff1c9 : 0xfff5f7fb);
        return convertView;
    }

    private static final class ViewHolder {
        final TextView number, name, score;
        final Button delete;

        ViewHolder(View view) {
            number = view.findViewById(R.id.item_rank_number);
            name = view.findViewById(R.id.item_rank_name);
            score = view.findViewById(R.id.item_rank_score);
            delete = view.findViewById(R.id.item_rank_delete);
        }
    }
}
