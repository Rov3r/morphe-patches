package com.rov3r.extension.vsco;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RelativeLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.ByteArrayOutputStream;
import java.lang.reflect.Field;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** VSCO 508 search history. No query history, network client or credentials. */
public final class RecentProfilesPatch {
    private static final String FRAGMENT = "com.vsco.cam.search.SearchFragment";
    private static final String TAG = "rov3r_recent_profiles";
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private RecentProfilesPatch() {}

    private static Object field(Object object, String name) throws ReflectiveOperationException {
        Field field = object.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(object);
    }

    private static Object singleton(String type, String name) throws ReflectiveOperationException {
        Field field = Class.forName(type).getDeclaredField(name);
        field.setAccessible(true);
        return field.get(null);
    }

    private static Object call(Object object, String name) throws ReflectiveOperationException {
        return object.getClass().getMethod(name).invoke(object);
    }

    private static String string(Object value) {
        return value instanceof String ? (String) value : "";
    }

    private static String owner() {
        try {
            Object repo = singleton("com.vsco.cam.account.v2.VscoAccountRepository", "b");
            Object account = call(repo, "e");
            if (!Boolean.TRUE.equals(call(account, "isLoggedIn"))) return "";
            return string(call(account, "getUserId"));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            return "";
        }
    }

    private static boolean enabled(Context context) {
        return PatchSettings.enabled(context, PatchSettings.RECENT_PROFILES, true);
    }

    /** Only injected into SearchProfilesItemAdapterDelegate$1.onClick. */
    public static void onSearchResultClick(View view) {
        try {
            if (view == null || !enabled(view.getContext())) return;
            String owner = owner();
            if (owner.isEmpty()) return;
            Object result = view.getTag();
            if (result == null || !result.getClass().getName().equals("com.vsco.cam.search.SearchResult")) return;
            Object model = field(result, "a");
            String id = string(call(result, "a")); // site ID used by native navigation
            String username = string(call(model, "j")); // site subdomain
            String name = string(call(model, "g")); // grid name
            if (!id.matches("[1-9][0-9]{0,9}") || username.isEmpty()) return;
            // Capture the already-displayed thumbnail, not its URL or an auth-bearing model.
            View avatar = view.findViewById(res(view.getContext(), "id", "user_row_image"));
            Bitmap thumbnail = snapshot(avatar);
            Context app = view.getContext().getApplicationContext();
            WORKER.execute(() -> {
                byte[] bytes = null;
                if (thumbnail != null) {
                    try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                        if (thumbnail.compress(Bitmap.CompressFormat.PNG, 100, out)) bytes = out.toByteArray();
                    } catch (Exception ignored) {
                    } finally {
                        thumbnail.recycle();
                    }
                }
                RecentProfileHistory.record(app, owner, id, username, name, bytes);
            });
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            // A failed optional history action must never prevent native navigation.
        }
    }

    /** VSCO 508's VscoProfileImageView is a FrameLayout containing an ImageView. */
    private static ImageView avatarImage(View avatar) {
        if (avatar instanceof ImageView) return (ImageView) avatar;
        if (avatar == null) return null;
        try {
            Object image = call(avatar, "getImageView");
            return image instanceof ImageView ? (ImageView) image : null;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    private static Bitmap snapshot(View avatar) {
        ImageView view = avatarImage(avatar);
        if (view == null || view.getDrawable() == null
            || view.getWidth() <= 0 || view.getHeight() <= 0) return null;
        Bitmap bitmap = null;
        try {
            bitmap = Bitmap.createBitmap(72, 72, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(bitmap);
            canvas.scale(72f / view.getWidth(), 72f / view.getHeight());
            view.draw(canvas);
            return bitmap;
        } catch (RuntimeException ignored) {
            if (bitmap != null) bitmap.recycle();
            return null;
        }
    }

    private static void restoreAvatar(View avatar, byte[] bytes) {
        if (bytes == null || bytes.length == 0) return;
        try {
            ImageView image = avatarImage(avatar);
            if (image == null) return;
            Bitmap bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
            if (bitmap != null) image.setImageBitmap(bitmap);
        } catch (RuntimeException | LinkageError ignored) {
            // A missing or incompatible thumbnail must not hide the history row.
        }
    }

    /** Bind the actual native row, independently of fragment or account state. */
    private static boolean bindRow(View row, RecentProfileHistory.Entry entry) {
        Context context = row.getContext();
        View usernameView = row.findViewById(res(context, "id", "user_row_grid"));
        View nameView = row.findViewById(res(context, "id", "user_row_name"));
        View removeView = row.findViewById(res(context, "id", "follow"));
        if (!(usernameView instanceof TextView) || !(nameView instanceof TextView)
            || !(removeView instanceof TextView)) return false;
        TextView username = (TextView) usernameView;
        TextView name = (TextView) nameView;
        username.setText(entry.username);
        name.setText(entry.name);
        name.setVisibility(entry.name.isEmpty() || entry.name.equals(entry.username) ? View.GONE : View.VISIBLE);
        restoreAvatar(row.findViewById(res(context, "id", "user_row_image")), entry.avatar);
        return true;
    }

    /** Call on search creation and when the native search fragment becomes active again. */
    public static void attach(Object fragment) {
        try {
            if (fragment == null || !FRAGMENT.equals(fragment.getClass().getName())) return;
            Object rootObject = field(fragment, "s");
            Object headerObject = field(fragment, "l");
            if (!(rootObject instanceof RelativeLayout) || !(headerObject instanceof ViewGroup)) return;
            RelativeLayout root = (RelativeLayout) rootObject;
            ViewGroup header = (ViewGroup) headerObject;
            if (root.getId() != res(root.getContext(), "id", "search_layout")) return;
            Panel existing = root.findViewWithTag(TAG);
            if (existing != null) {
                existing.refresh();
                return;
            }
            if (!enabled(root.getContext())) return;
            Object input = field(header, "i");
            if (!(input instanceof EditText) || header.getParent() != root) return;
            Panel panel = new Panel(root, (EditText) input, fragment);
            RelativeLayout.LayoutParams params = new RelativeLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            params.addRule(RelativeLayout.BELOW, header.getId());
            root.addView(panel, root.indexOfChild(header) + 1, params);
            panel.refresh();
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            // Keep the original search UI intact if host members/layout are unavailable.
        }
    }

    private static int res(Context context, String type, String name) {
        return context.getResources().getIdentifier(name, type, context.getPackageName());
    }

    private static int dp(Context context, int value) {
        return (int) (context.getResources().getDisplayMetrics().density * value + .5f);
    }

    private static void selectable(View view) {
        TypedValue value = new TypedValue();
        if (view.getContext().getTheme().resolveAttribute(android.R.attr.selectableItemBackground, value, true)) {
            view.setBackgroundResource(value.resourceId);
        }
    }

    /** Use exactly the existing search profile navigation route; authorization remains with VSCO. */
    private static boolean open(Object fragment, RecentProfileHistory.Entry entry) {
        try {
            Object activity = call(fragment, "getActivity");
            if (activity == null) return false;
            Object nav = call(activity, "H");
            Object intents = singleton("com.vsco.cam.intents.profile.ProfileFragmentIntents", "b");
            Class<?> tab = Class.forName("com.vsco.cam.intents.profile.ProfileTabDestination");
            Class<?> source = Class.forName("com.vsco.cam.analytics.api.EventViewSource");
            Class<?> destination = Class.forName("com.vsco.cam.intents.BaseVscoFragment");
            Object target = intents.getClass().getMethod("d", String.class, String.class, tab, source, boolean.class)
                .invoke(intents, entry.id, entry.username, singleton(tab.getName(), "b"),
                    singleton(source.getName(), "m"), false);
            if (!destination.isInstance(target)) return false;
            nav.getClass().getMethod("b", destination).invoke(nav, target);
            return true;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            return false;
        }
    }

    private static final class Panel extends LinearLayout {
        private final EditText query;
        private final Object fragment;
        private final ScrollView scroll;
        private final LinearLayout rows;
        private final TextView title;
        private final TextView clear;
        private final View[] nativeContent;
        private final int[] originalMargins;
        private final SharedPreferences prefs;
        private final SharedPreferences.OnSharedPreferenceChangeListener listener;
        private final TextWatcher watcher;
        private int generation;
        private String renderedOwner = "";

        Panel(RelativeLayout root, EditText query, Object fragment) {
            super(root.getContext());
            this.query = query;
            this.fragment = fragment;
            Context context = getContext();
            setTag(TAG);
            setOrientation(VERTICAL);
            setVisibility(GONE);
            int background = res(context, "color", "ds_color_content_background");
            if (background != 0) setBackgroundResource(background);

            // The original search surfaces retain their native layout and visibility.
            nativeContent = new View[] {root.findViewById(res(context, "id", "recycler_view_pager")),
                root.findViewById(res(context, "id", "suggested_users")),
                root.findViewById(res(context, "id", "search_null_state_container"))};
            originalMargins = new int[nativeContent.length];
            for (int i = 0; i < nativeContent.length; i++) {
                if (nativeContent[i] != null && nativeContent[i].getLayoutParams() instanceof RelativeLayout.LayoutParams) {
                    originalMargins[i] = ((RelativeLayout.LayoutParams) nativeContent[i].getLayoutParams()).topMargin;
                }
            }
            LinearLayout bar = new LinearLayout(context);
            bar.setGravity(Gravity.CENTER_VERTICAL);
            bar.setPadding(dp(context, 16), 0, dp(context, 16), 0);
            title = new TextView(context);
            title.setText("Recently viewed profiles");
            title.setTypeface(title.getTypeface(), Typeface.BOLD);
            title.setTextSize(16);
            bar.addView(title, new LinearLayout.LayoutParams(0, dp(context, 48), 1));
            title.setGravity(Gravity.CENTER_VERTICAL);
            clear = new TextView(context);
            clear.setText("Clear all");
            clear.setGravity(Gravity.CENTER);
            clear.setMinHeight(dp(context, 48));
            clear.setMinWidth(dp(context, 72));
            clear.setContentDescription("Clear all recently viewed profiles");
            selectable(clear);
            clear.setOnClickListener(v -> mutate(null));
            bar.addView(clear);
            addView(bar);
            scroll = new ScrollView(context);
            rows = new LinearLayout(context);
            rows.setOrientation(VERTICAL);
            scroll.addView(rows);
            addView(scroll, new LinearLayout.LayoutParams(-1, dp(context, 234)));
            addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> shift(getVisibility() == VISIBLE ? b - t : 0));

            prefs = PatchSettings.preferences(context);
            listener = (p, key) -> {
                if (PatchSettings.RECENT_PROFILES.equals(key)) refresh();
            };
            watcher = new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                @Override public void onTextChanged(CharSequence s, int start, int before, int count) { refresh(); }
                @Override public void afterTextChanged(Editable s) {}
            };
        }

        @Override protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            prefs.registerOnSharedPreferenceChangeListener(listener);
            query.addTextChangedListener(watcher);
            refresh();
        }

        @Override protected void onDetachedFromWindow() {
            generation++;
            prefs.unregisterOnSharedPreferenceChangeListener(listener);
            query.removeTextChangedListener(watcher);
            hide();
            super.onDetachedFromWindow();
        }

        private void shift(int height) {
            for (int i = 0; i < nativeContent.length; i++) {
                View view = nativeContent[i];
                if (view == null || !(view.getLayoutParams() instanceof RelativeLayout.LayoutParams)) continue;
                RelativeLayout.LayoutParams params = (RelativeLayout.LayoutParams) view.getLayoutParams();
                int target = originalMargins[i] + height;
                if (params.topMargin != target) {
                    params.topMargin = target;
                    view.setLayoutParams(params);
                }
            }
        }

        private void hide() {
            setVisibility(GONE);
            shift(0);
            rows.removeAllViews();
            renderedOwner = "";
        }

        private boolean eligible(String account) {
            return !account.isEmpty() && account.equals(owner()) && enabled(getContext())
                && query.getText().length() == 0 && isAttachedToWindow();
        }

        void refresh() {
            int request = ++generation;
            String account = owner();
            if (!eligible(account)) {
                hide();
                return;
            }
            if (!account.equals(renderedOwner)) hide();
            Context app = getContext().getApplicationContext();
            WORKER.execute(() -> {
                List<RecentProfileHistory.Entry> entries = RecentProfileHistory.read(app, account);
                MAIN.post(() -> {
                    if (request != generation) return;
                    if (eligible(account)) render(account, entries);
                    else hide();
                });
            });
        }

        private void render(String account, List<RecentProfileHistory.Entry> entries) {
            try {
                if (entries.isEmpty()) {
                    hide();
                    return;
                }
                rows.removeAllViews();
                renderedOwner = account;
                LayoutInflater inflater = LayoutInflater.from(getContext());
                int layout = res(getContext(), "layout", "search_user_row");
                if (layout == 0) { hide(); return; }
                for (RecentProfileHistory.Entry entry : entries) {
                    View row = inflater.inflate(layout, rows, false);
                    if (!bindRow(row, entry)) {
                        hide(); return;
                    }
                    TextView username = row.findViewById(res(getContext(), "id", "user_row_grid"));
                    TextView remove = row.findViewById(res(getContext(), "id", "follow"));
                    title.setTextColor(username.getCurrentTextColor());
                    clear.setTextColor(username.getCurrentTextColor());
                    remove.setText("×");
                    remove.setTextColor(username.getCurrentTextColor());
                    remove.setContentDescription("Remove " + entry.username + " from recently viewed profiles");
                    remove.setMinWidth(dp(getContext(), 48));
                    remove.setMinHeight(dp(getContext(), 48));
                    selectable(remove);
                    remove.setOnClickListener(v -> mutate(entry.id));
                    selectable(row);
                    row.setOnClickListener(v -> {
                        if (!eligible(account) || !account.equals(renderedOwner)) return;
                        if (open(fragment, entry)) {
                            Context app = getContext().getApplicationContext();
                            WORKER.execute(() -> RecentProfileHistory.record(app, account, entry.id,
                                entry.username, entry.name, entry.avatar));
                        }
                    });
                    rows.addView(row);
                }
                // Native row is 78dp; display up to three at once and scroll for the rest.
                scroll.getLayoutParams().height = dp(getContext(), Math.min(entries.size(), 3) * 78);
                scroll.requestLayout();
                scroll.scrollTo(0, 0);
                setVisibility(VISIBLE);
            } catch (RuntimeException | LinkageError ignored) {
                hide();
            }
        }

        private void mutate(String id) {
            String account = renderedOwner;
            if (!eligible(account)) { hide(); return; }
            Context app = getContext().getApplicationContext();
            generation++;
            hide();
            WORKER.execute(() -> {
                if (id == null) RecentProfileHistory.clear(app, account);
                else RecentProfileHistory.remove(app, account, id);
                MAIN.post(this::refresh);
            });
        }
    }
}
