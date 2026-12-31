package com.rov3r.extension.vsco;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.net.MalformedURLException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import javax.net.ssl.SSLException;

/** Bounded, local-only download outcomes. Never include exception messages or media identifiers. */
final class DownloadDiagnostics {
    private static final String KEY = "download_diagnostics";
    private static final int MAX_ENTRIES = 20;

    enum Source { POST, PROFILE }

    enum Stage {
        DESTINATION, USER_FOLDER, HTTP_RESPONSE, HLS_DOWNLOAD, HLS_PLAYLIST_HTTP,
        HLS_SEGMENT_HTTP, CREATE_DOCUMENT, OPEN_INPUT, OPEN_OUTPUT, READ_MEDIA,
        WRITE_DOCUMENT, CLOSE_DOCUMENT, EMPTY_MEDIA
    }

    private final Source source;
    private final boolean video;
    final boolean organizeByUsername;
    private final long started = System.nanoTime();
    private Stage stage = Stage.DESTINATION;
    private int httpStatus;
    private long bytes;
    private String error = "none";

    DownloadDiagnostics(Source source, boolean video, boolean organizeByUsername) {
        this.source = source;
        this.video = video;
        this.organizeByUsername = organizeByUsername;
    }

    void stage(Stage stage) {
        this.stage = stage;
    }

    void httpStatus(int status) {
        httpStatus = status >= 100 && status <= 599 ? status : 0;
        if (httpStatus >= 300 || (status != 0 && httpStatus < 200)) {
            error = "HTTP_STATUS";
        }
    }

    void bytesWritten(int count) {
        bytes += count;
    }

    boolean hasBytes() {
        return bytes > 0;
    }

    void failure(Exception failure) {
        if (failure instanceof HlsDownloader.HttpStatusException) {
            HlsDownloader.HttpStatusException http = (HlsDownloader.HttpStatusException) failure;
            stage = http.playlist ? Stage.HLS_PLAYLIST_HTTP : Stage.HLS_SEGMENT_HTTP;
            httpStatus(http.status);
            error = "HTTP_STATUS";
        } else if (failure instanceof SecurityException) {
            error = "SECURITY";
        } else if (failure instanceof SocketTimeoutException) {
            error = "TIMEOUT";
        } else if (failure instanceof UnknownHostException) {
            error = "DNS";
        } else if (failure instanceof SSLException) {
            error = "TLS";
        } else if (failure instanceof MalformedURLException) {
            error = "INVALID_URL";
        } else if (failure instanceof FileNotFoundException) {
            error = "FILE_NOT_FOUND";
        } else if (failure instanceof IOException) {
            error = "IO";
        } else {
            error = "RUNTIME";
        }
    }

    void record(Context context, boolean saved) {
        // All fields are fixed labels, booleans or numbers; never serialize exception text,
        // URLs, file names, destination URIs, user names, post IDs or response headers.
        String line = (saved ? "SAVED" : "FAILED")
            + " source=" + source + " media=" + (video ? "video" : "image")
            + " usernameFolders=" + organizeByUsername + " stage=" + stage
            + " error=" + (!saved && "none".equals(error) ? "NO_RESULT" : error)
            + " http=" + (httpStatus == 0 ? "-" : Integer.toString(httpStatus))
            + " bytes=" + bytes + " elapsedMs=" + ((System.nanoTime() - started) / 1000000L);
        try {
            append(context, line);
        } catch (RuntimeException ignored) {
            // Diagnostics must never interrupt a download.
        }
    }

    private static synchronized void append(Context context, String line) {
        SharedPreferences prefs = PatchSettings.preferences(context);
        String history = prefs.getString(KEY, "");
        String[] lines = history.isEmpty() ? new String[0] : history.split("\\n");
        StringBuilder bounded = new StringBuilder();
        for (int i = Math.max(0, lines.length - MAX_ENTRIES + 1); i < lines.length; i++) {
            bounded.append(lines[i]).append('\n');
        }
        bounded.append(line);
        prefs.edit().putString(KEY, bounded.toString()).apply();
    }

    static synchronized String report(Context context) {
        String history = PatchSettings.preferences(context).getString(KEY, "");
        return "Rov3r VSCO download diagnostics (oldest first)\n"
            + (history.isEmpty() ? "No completed download attempts." : history);
    }

    static synchronized void clear(Context context) {
        PatchSettings.preferences(context).edit().remove(KEY).apply();
    }
}
