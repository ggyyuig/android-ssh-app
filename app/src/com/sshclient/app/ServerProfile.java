package com.sshclient.app;

import org.json.JSONException;
import org.json.JSONObject;

/**
 * 服务器配置数据模型。
 * 通过 JSONObject 序列化后可存入 SharedPreferences。
 */
public class ServerProfile {

    public long id;
    public String name = "";
    public String host = "";
    public String user = "";
    public int port = 22;
    public String authType = "password";
    public String privateKey = "";
    public String passphrase = "";
    public String password = "";

    public ServerProfile() {
    }

    public JSONObject toJson() {
        JSONObject json = new JSONObject();
        try {
            json.put("id", id);
            json.put("name", name == null ? "" : name);
            json.put("host", host == null ? "" : host);
            json.put("user", user == null ? "" : user);
            json.put("port", port);
            json.put("authType", authType == null ? "password" : authType);
            json.put("privateKey", privateKey == null ? "" : privateKey);
            json.put("passphrase", passphrase == null ? "" : passphrase);
            json.put("password", password == null ? "" : password);
        } catch (JSONException e) {
            // key 均为常量，正常情况下不会走到这里
        }
        return json;
    }

    public static ServerProfile fromJson(JSONObject json) {
        ServerProfile profile = new ServerProfile();
        profile.id = json.optLong("id", 0);
        profile.name = json.optString("name", "");
        profile.host = json.optString("host", "");
        profile.user = json.optString("user", "");
        profile.port = json.optInt("port", 22);
        profile.authType = json.optString("authType", "password");
        profile.privateKey = json.optString("privateKey", "");
        profile.passphrase = json.optString("passphrase", "");
        profile.password = json.optString("password", "");
        return profile;
    }

    /** 列表中显示的摘要，例如 root@192.168.1.10:22 */
    public String summary() {
        return user + "@" + host + ":" + port;
    }
}
