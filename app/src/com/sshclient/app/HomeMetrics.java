package com.sshclient.app;

import java.util.Locale;

final class HomeMetrics {
    // Bounded, read-only Linux metrics; no remote file writes and no input from profiles.
    static final String COMMAND =
        "export LC_ALL=C; "
        + "cpu(){ awk '$1==\"cpu\" {t=0; for(j=2;j<=9;j++)t+=$j; print t, $5+$6; exit}' /proc/stat 2>/dev/null; }; "
        + "net(){ awk -F '[: ]+' 'NR>2 {i=($1==\"\"?2:1); if($i!=\"lo\"){r+=$(i+1);t+=$(i+9);n++}} END{if(n)printf \"%.0f %.0f\",r,t}' /proc/net/dev 2>/dev/null; }; "
        + "a=$(cpu); x=$(net); sleep 1; b=$(cpu); y=$(net); "
        + "awk -v a=\"$a\" -v b=\"$b\" -v x=\"$x\" -v y=\"$y\" '"
        + "BEGIN{c=\"-\";r=\"-\";t=\"-\";"
        + "if(split(a,A)==2&&split(b,B)==2&&B[1]>A[1]){q=100*(1-(B[2]-A[2])/(B[1]-A[1]));if(q>=0&&q<=100)c=sprintf(\"%.0f\",q)};"
        + "if(split(x,X)==2&&split(y,Y)==2&&Y[1]>=X[1]&&Y[2]>=X[2]){r=sprintf(\"%.0f\",Y[1]-X[1]);t=sprintf(\"%.0f\",Y[2]-X[2])}} "
        + "$1==\"MemTotal:\"{m=$2} $1==\"MemAvailable:\"{v=$2;has=1} "
        + "END{p=\"-\";if(m>0&&has&&v<=m)p=sprintf(\"%.0f\",100*(m-v)/m);printf \"SSH_METRICS %s %s %s %s\\n\",c,p,r,t}' /proc/meminfo 2>/dev/null";

    final long time;
    final long cpu, memory, rx, tx;
    private HomeMetrics(long time, long cpu, long memory, long rx, long tx) {
        this.time=time; this.cpu=cpu; this.memory=memory; this.rx=rx; this.tx=tx;
    }
    static HomeMetrics fromOutput(String output, long time) {
        if (output == null) return null;
        for (String line : output.split("\\r?\\n")) {
            String[] pieces = line.trim().split("\\s+");
            if (pieces.length == 5 && "SSH_METRICS".equals(pieces[0])) {
                HomeMetrics reading = parse(pieces, time);
                if (reading != null) return reading;
            }
        }
        return null;
    }
    private static HomeMetrics parse(String[] a, long time) {
        try {
            long cpu = number(a[1], 100), mem = number(a[2], 100);
            long rx = number(a[3], Long.MAX_VALUE), tx = number(a[4], Long.MAX_VALUE);
            return cpu < 0 && mem < 0 && rx < 0 && tx < 0 ? null : new HomeMetrics(time,cpu,mem,rx,tx);
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }
    private static long number(String value, long max) {
        if ("-".equals(value)) return -1;
        if (!value.matches("[0-9]{1,19}")) throw new IllegalArgumentException();
        long n = Long.parseLong(value);
        if (n > max) throw new IllegalArgumentException();
        return n;
    }
    boolean fresh(long now) { return now >= time && now - time <= 25000L; }
    String encode() { return time + "," + token(cpu) + "," + token(memory) + "," + token(rx) + "," + token(tx); }
    static HomeMetrics decode(String raw) {
        if (raw == null) return null;
        String[] a = raw.split(",", -1);
        if (a.length != 5) return null;
        try { return parse(a, Long.parseLong(a[0])); }
        catch (NumberFormatException bad) { return null; }
    }
    private static String token(long n) { return n < 0 ? "-" : Long.toString(n); }
    static String percent(long n) { return n < 0 ? "—" : n + "%"; }
    static String speed(long bytes) {
        if (bytes < 0) return "—";
        if (bytes < 1024) return bytes + " B/s";
        if (bytes < 1048576) return String.format(Locale.ROOT, "%.1f KiB/s", bytes / 1024.0);
        return String.format(Locale.ROOT, "%.1f MiB/s", bytes / 1048576.0);
    }
}
