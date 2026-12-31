package com.rov3r.extension.vsco;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.ByteArrayOutputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.MalformedURLException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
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

    // Only fixed, non-identifying labels are retained. Never keep the URLs or error body.
    static final class UrlFacts {
        final String normalization;
        final String query;

        private UrlFacts(String normalization, String query) {
            this.normalization = normalization;
            this.query = query;
        }

        static UrlFacts compare(String original, String request) {
            if (original == null || request == null) {
                return new UrlFacts("UNKNOWN", "UNKNOWN");
            }
            String normalized = Reflect.ensureHttps(original);
            String normalization = original.equals(request) ? "SAME"
                : normalized.equals(request) ? "SCHEME_ONLY" : "CHANGED";
            String query = "UNKNOWN";
            try {
                String before = URI.create(normalized).getRawQuery();
                String after = URI.create(request).getRawQuery();
                if (before == null && after == null) query = "ABSENT";
                else if (before == null) query = "ADDED";
                else if (after == null) query = "REMOVED";
                else if (Objects.equals(before, after)) query = "PRESERVED";
                else query = "CHANGED";
            } catch (IllegalArgumentException ignored) {
                // Do not retain malformed input.
            }
            return new UrlFacts(normalization, query);
        }
    }

    private static final int MAX_ERROR_BYTES = 4096;
    private static final Pattern ERROR_CODE = Pattern.compile(
        "<Code>\\s*([A-Za-z_]{1,48})\\s*</Code>"
            + "|\"(?:code|error)\"\\s*:\\s*\"([A-Za-z_]{1,48})\"",
        Pattern.CASE_INSENSITIVE
    );

    private UrlFacts urlFacts = new UrlFacts("UNKNOWN", "UNKNOWN");
    private String finalUrl = "UNKNOWN";
    private String serverError = "UNKNOWN";
    private String authChallenge = "UNKNOWN";

    void urlFacts(UrlFacts facts) {
        if (facts != null) urlFacts = facts;
    }

    void inspectHttpResponse(HttpURLConnection connection, String requestedUrl, int status) {
        try {
            // This only detects a changed final URL, not redirects back to the same URL.
            finalUrl = requestedUrl.equals(connection.getURL().toString()) ? "SAME" : "CHANGED";
            if (status != 401 && status != 403) return;
            authChallenge = connection.getHeaderField("WWW-Authenticate") == null ? "NO" : "YES";
            serverError = classifyCode(connection.getHeaderField("x-amz-error-code"));
            if ("UNKNOWN".equals(serverError)) {
                serverError = classifyCode(connection.getHeaderField("x-ms-error-code"));
            }
            if ("UNKNOWN".equals(serverError)) {
                // Read only immediately available bytes from the existing error response.
                // Do not wait for a body, retry the request, or store any raw response.
                InputStream input = connection.getErrorStream();
                if (input != null) {
                    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                    byte[] chunk = new byte[512];
                    while (bytes.size() < MAX_ERROR_BYTES) {
                        int available = input.available();
                        if (available <= 0) break;
                        int count = input.read(chunk, 0, Math.min(chunk.length,
                            Math.min(available, MAX_ERROR_BYTES - bytes.size())));
                        if (count <= 0) break;
                        bytes.write(chunk, 0, count);
                    }
                    serverError = classifyBody(new String(bytes.toByteArray(), StandardCharsets.UTF_8));
                }
            }
        } catch (IOException | RuntimeException ignored) {
            // Best effort only; diagnostics must not change the transfer result.
        }
    }

    static String classifyBody(String body) {
        if (body == null) return "UNKNOWN";
        Matcher matcher = ERROR_CODE.matcher(body);
        while (matcher.find()) {
            String category = classifyCode(matcher.group(1) != null ? matcher.group(1) : matcher.group(2));
            if (!"UNKNOWN".equals(category)) return category;
        }
        return "UNKNOWN";
    }

    static String classifyCode(String code) {
        if (code == null) return "UNKNOWN";
        switch (code.trim()) {
            case "ExpiredToken":
            case "RequestExpired":
            case "TokenExpired":
            case "expired_token":
                return "EXPIRED";
            case "SignatureDoesNotMatch":
            case "InvalidSignature":
            case "InvalidToken":
            case "invalid_token":
            case "invalid_signature":
                return "INVALID_SIGNATURE_OR_TOKEN";
            case "AccessDenied":
            case "Forbidden":
            case "AuthorizationFailure":
            case "access_denied":
            case "insufficient_scope":
                return "ACCESS_DENIED";
            case "AuthenticationFailed":
            case "InvalidAccessKeyId":
            case "Unauthorized":
            case "unauthorized":
                return "AUTH_REQUIRED";
            default:
                return "UNKNOWN";
        }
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
            + " normalization=" + urlFacts.normalization + " query=" + urlFacts.query
            + " finalUrl=" + finalUrl + " serverError=" + serverError
            + " authChallenge=" + authChallenge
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
