package com.sshclient.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;
import com.jcraft.jsch.HostKey;
import com.jcraft.jsch.HostKeyRepository;
import com.jcraft.jsch.UserInfo;
import java.security.MessageDigest;

// A saved login is not proof of server identity. Automatic login requires a verified key.
final class ServerTrust implements HostKeyRepository {
    interface Confirm { boolean approve(String fingerprint); }
    private final SharedPreferences prefs;
    private final String endpoint;
    private final Confirm confirm;
    ServerTrust(Context context, ServerProfile profile, Confirm confirm) {
        prefs = context.getApplicationContext().getSharedPreferences("verified_ssh_hosts", Context.MODE_PRIVATE);
        endpoint = profile.host + ":" + profile.port;
        this.confirm = confirm;
    }
    boolean known() { return prefs.contains(endpoint); }
    @Override public int check(String host, byte[] presented) {
        try {
            String fingerprint = "SHA256:" + Base64.encodeToString(MessageDigest.getInstance("SHA-256")
                    .digest(presented), Base64.NO_WRAP | Base64.NO_PADDING);
            String saved = prefs.getString(endpoint, null);
            if (saved != null) return saved.equals(fingerprint) ? OK : CHANGED;
            if (confirm == null || !confirm.approve(fingerprint)) return NOT_INCLUDED;
            return prefs.edit().putString(endpoint, fingerprint).commit() ? OK : NOT_INCLUDED;
        } catch (Exception rejected) {
            return NOT_INCLUDED;
        }
    }
    @Override public void add(HostKey key, UserInfo info) {}
    @Override public void remove(String host, String type) {}
    @Override public void remove(String host, String type, byte[] key) {}
    @Override public String getKnownHostsRepositoryID() { return "locally-verified"; }
    @Override public HostKey[] getHostKey() { return new HostKey[0]; }
    @Override public HostKey[] getHostKey(String host, String type) { return getHostKey(); }
}
