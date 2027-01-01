package com.rov3r.extension.vsco;

import android.content.Context;
import android.graphics.BitmapFactory;
import android.view.View;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.URI;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/** VSCO 508's displayed photo source, not a screenshot or a transformed bitmap. */
@SuppressWarnings({"unused", "JavaReflectionMemberAccess"})
public final class NativePhotoCache {
    private static final String FEED_MODEL =
        "com.vsco.cam.explore.mediamodels.FeedImageMediaModel";
    private static final int MAX_BINDINGS = 64;
    private static final List<Binding> bindings = new ArrayList<>();

    private NativePhotoCache() {
    }

    public static String selectDetailUrl(View view, String nativeUrl, Object model) {
        return select(view, nativeUrl, model, false);
    }

    public static String selectFeedUrl(View view, String nativeUrl, Object model) {
        return select(view, nativeUrl, model, true);
    }

    private static String select(View view, String nativeUrl, Object model, boolean feed) {
        if (view == null) return nativeUrl;
        // Remove a prior binding for this recycled view even on non-photo binds.
        remember(view, null, null);
        if (model == null || (feed && !FEED_MODEL.equals(model.getClass().getName()))) {
            return nativeUrl;
        }
        try {
            if (Boolean.TRUE.equals(model.getClass().getMethod("isDsco").invoke(model))) {
                return nativeUrl;
            }
            String selected = nativeUrl;
            if (PatchSettings.enabled(view.getContext(), PatchSettings.FORCE_FULL_RESOLUTION, false)) {
                String original = (String) model.getClass().getMethod("getResponsiveImageUrl").invoke(model);
                String full = DownloadPostsPatch.fullQualityUrl(original, false);
                if (isHttps(full)) selected = full;
            }
            if (isHttps(selected)) remember(view, model, selected);
            return selected;
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return nativeUrl;
        }
    }

    private static boolean isHttps(String url) {
        if (url == null) return false;
        try {
            URI uri = URI.create(url);
            return "https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null
                && uri.getRawUserInfo() == null;
        } catch (IllegalArgumentException ignored) {
            return false;
        }
    }

    private static synchronized void remember(View view, Object model, String url) {
        Iterator<Binding> iterator = bindings.iterator();
        while (iterator.hasNext()) {
            Binding binding = iterator.next();
            View previous = binding.view.get();
            if (previous == null || previous == view || binding.model.get() == null) {
                iterator.remove();
            }
        }
        if (model != null && url != null) {
            if (bindings.size() >= MAX_BINDINGS) bindings.remove(0);
            bindings.add(new Binding(view, model, url));
        }
    }

    /** Capture the current bound request on the UI thread; never scan unrelated cache entries. */
    static synchronized String boundUrl(Context context, Object model, String originalUrl) {
        boolean force = PatchSettings.enabled(context, PatchSettings.FORCE_FULL_RESOLUTION, false);
        for (int i = bindings.size() - 1; i >= 0; i--) {
            Binding binding = bindings.get(i);
            View view = binding.view.get();
            if (binding.model.get() == model && view != null && view.isAttachedToWindow()
                && view.isShown() && (!force || binding.url.equals(originalUrl))) {
                return binding.url;
            }
        }
        return null;
    }

    /**
     * Cache-only lookup on the download worker. The 508 Glide source key is
     * OriginalKey(fetcher.getId(), EmptySignature); both HTTP fetchers use
     * GlideUrl's original URL as their id. Never run another Glide request.
     */
    static BufferedInputStream open(Context context, String url, String mimeType) {
        if (!isHttps(url)) return null;
        FileInputStream input = null;
        try {
            Class<?> glide = Class.forName("com.bumptech.glide.Glide");
            Object instance = glide.getDeclaredMethod("c", Context.class).invoke(null, context);
            Object engine = getField(instance, "b");
            Object provider = getField(engine, "g");
            Method getDisk = provider.getClass().getDeclaredMethod("a");
            getDisk.setAccessible(true);
            Object disk = getDisk.invoke(provider);
            Class<?> key = Class.forName("com.bumptech.glide.load.Key");
            Class<?> signature = Class.forName("com.bumptech.glide.signature.EmptySignature");
            Field empty = signature.getDeclaredField("a");
            empty.setAccessible(true);
            Class<?> originalKey = Class.forName("com.bumptech.glide.load.engine.OriginalKey");
            Constructor<?> constructor = originalKey.getDeclaredConstructor(String.class, key);
            constructor.setAccessible(true);
            Object sourceKey = constructor.newInstance(url, empty.get(null));
            Class<?> diskCache = Class.forName("com.bumptech.glide.load.engine.cache.DiskCache");
            File file = (File) diskCache.getMethod("b", key).invoke(disk, sourceKey);
            if (file == null || !file.isFile() || file.length() == 0) return null;
            // Check encoded image type without allocating or re-encoding a bitmap.
            // The existing destination filename/MIME must still agree with the bytes.
            input = new FileInputStream(file);
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inJustDecodeBounds = true;
            BitmapFactory.decodeFileDescriptor(input.getFD(), null, options);
            if (options.outWidth <= 0 || options.outHeight <= 0
                || !mimeType.equals(options.outMimeType)) {
                input.close();
                return null;
            }
            input.getChannel().position(0);
            return new BufferedInputStream(input);
        } catch (ReflectiveOperationException | IOException | RuntimeException | LinkageError ignored) {
            if (input != null) {
                try {
                    input.close();
                } catch (IOException ignoredClose) {
                    // Cache eviction or unreadable data is a normal miss.
                }
            }
            return null;
        }
    }

    private static Object getField(Object target, String name) throws ReflectiveOperationException {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }

    private static final class Binding {
        final WeakReference<View> view;
        final WeakReference<Object> model;
        final String url;

        Binding(View view, Object model, String url) {
            this.view = new WeakReference<>(view);
            this.model = new WeakReference<>(model);
            this.url = url;
        }
    }
}
