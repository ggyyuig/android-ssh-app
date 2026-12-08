package com.sshclient.app;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * 服务器配置的持久化存储。
 * 使用 SharedPreferences（name=servers, key=list），内容为 JSONArray。
 */
public class ServerStore {

    private static final String PREFS_NAME = "servers";
    private static final String KEY_LIST = "list";

    private final SharedPreferences prefs;

    public ServerStore(Context context) {
        prefs = context.getApplicationContext()
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    /** 读取全部服务器，按保存顺序排列。 */
    public synchronized List<ServerProfile> list() {
        List<ServerProfile> result = new ArrayList<ServerProfile>();
        String raw = prefs.getString(KEY_LIST, "[]");
        try {
            JSONArray array = new JSONArray(raw);
            for (int i = 0; i < array.length(); i++) {
                JSONObject json = array.optJSONObject(i);
                if (json != null) {
                    result.add(ServerProfile.fromJson(json));
                }
            }
        } catch (Exception e) {
            // 数据损坏时返回空列表，避免应用崩溃
        }
        return result;
    }

    /** 按 id 查找，找不到返回 null。 */
    public synchronized ServerProfile get(long id) {
        List<ServerProfile> all = list();
        for (int i = 0; i < all.size(); i++) {
            ServerProfile profile = all.get(i);
            if (profile.id == id) {
                return profile;
            }
        }
        return null;
    }

    /** 新增或更新一条记录；新增时自动分配自增 id。 */
    public synchronized void save(ServerProfile profile) {
        List<ServerProfile> all = list();
        if (profile.id <= 0) {
            long maxId = 0;
            for (int i = 0; i < all.size(); i++) {
                if (all.get(i).id > maxId) {
                    maxId = all.get(i).id;
                }
            }
            profile.id = maxId + 1;
            all.add(profile);
        } else {
            boolean replaced = false;
            for (int i = 0; i < all.size(); i++) {
                if (all.get(i).id == profile.id) {
                    all.set(i, profile);
                    replaced = true;
                    break;
                }
            }
            if (!replaced) {
                all.add(profile);
            }
        }
        write(all);
    }

    /** 删除指定 id 的记录。 */
    public synchronized void delete(long id) {
        List<ServerProfile> all = list();
        for (int i = all.size() - 1; i >= 0; i--) {
            if (all.get(i).id == id) {
                all.remove(i);
            }
        }
        write(all);
    }

    private void write(List<ServerProfile> all) {
        JSONArray array = new JSONArray();
        for (int i = 0; i < all.size(); i++) {
            array.put(all.get(i).toJson());
        }
        prefs.edit().putString(KEY_LIST, array.toString()).apply();
    }
}
