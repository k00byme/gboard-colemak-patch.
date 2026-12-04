package app.keyboard.layout.runtime;

import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.SharedPreferences;
import android.text.InputType;
import android.view.Gravity;
import android.widget.EditText;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Expands user-defined Portuguese shortcuts when Gboard commits a space.
 * The built-in layout remap runtime remains separate and unchanged.
 *
 * The existing composing region is replaced by the expanded phrase through
 * the same native commitText call. No delete/reinsert sequence is performed.
 */
public final class ShortcutExpansionRuntime {
    private static final String TAG = "GboardShortcutExpansion";
    private static final String PREFS_NAME = "gboard_shortcut_expansion";
    private static final String PREFS_KEY = "shortcut_mappings";
    private static final String PREFERENCE_KEY = "gboard_custom_shortcut_expansion";

    private static volatile Context applicationContext;
    private static volatile Map<String, String> shortcutCache;
    private static volatile boolean shortcutEditorVisible;

    private ShortcutExpansionRuntime() {}

    /**
     * Called at the beginning of Loxx.t(CharSequence, int), the Gboard
     * commitText wrapper. For all inputs except one exact ASCII space, the
     * original CharSequence is returned unchanged.
     */
    public static CharSequence expandBeforeCommit(Object connection, CharSequence text) {
        if (text == null) return null;
        if (shortcutEditorVisible) return text;

        String commit = text.toString();
        if (commit.isEmpty() || commit.charAt(commit.length() - 1) != ' '
                || (commit.length() > 1 && commit.charAt(commit.length() - 2) == ' ')) {
            return text;
        }

        try {
            Context context = resolveApplicationContext();
            Map<String, String> shortcuts = getShortcuts(context);
            if (shortcuts.isEmpty()) return text;

            Object delegate = readField(connection, "a");
            if (delegate == null || delegate == connection) return text;

            Method getBeforeCursor = findMethod(delegate.getClass(), "gg", int.class);
            if (getBeforeCursor == null) return text;

            Object rawBefore = getBeforeCursor.invoke(delegate, 256);
            String before = rawBefore instanceof CharSequence
                    ? rawBefore.toString() : "";

            // Some Gboard paths commit only the separator; others commit the
            // composing word and its trailing space together. Support both.
            String commitContent = commit.substring(0, commit.length() - 1);
            int commitTokenStart = lastTokenStart(commitContent);
            String tokenFromCommit = commitContent.substring(commitTokenStart);

            int beforeTokenStart = lastTokenStart(before);
            String tokenFromBefore = before.substring(beforeTokenStart);

            boolean tokenIsInCommit = !tokenFromCommit.isEmpty();
            String token = tokenIsInCommit ? tokenFromCommit : tokenFromBefore;
            if (token.isEmpty()) return text;

            String expansion = shortcuts.get(token.toLowerCase(Locale.ROOT));
            if (expansion == null || expansion.trim().isEmpty()) return text;

            String sentenceContext;
            String commitPrefix;
            if (tokenIsInCommit) {
                commitPrefix = commitContent.substring(0, commitTokenStart);
                if (endsWithIgnoreCase(before, token)) {
                    sentenceContext = before.substring(0, before.length() - token.length());
                } else {
                    sentenceContext = before;
                    if (!commitPrefix.isEmpty() && !endsWithIgnoreCase(before, commitPrefix)) {
                        sentenceContext += commitPrefix;
                    }
                }
            } else {
                commitPrefix = "";
                sentenceContext = before.substring(0, beforeTokenStart);
            }

            boolean sentenceStart = isSentenceStart(sentenceContext);
            String adjusted = adjustInitialCase(expansion.trim(), sentenceStart);

            // Replacing the composing word through the original commitText
            // keeps Gboard's cursor handling and avoids delete/reinsert calls.
            return commitPrefix + adjusted + " ";
        } catch (Throwable error) {
            android.util.Log.w(TAG, "Shortcut expansion skipped; native commit is unchanged.", error);
            return text;
        }
    }

    private static int lastTokenStart(String text) {
        int start = text.length();
        while (start > 0) {
            int codePoint = text.codePointBefore(start);
            if (!Character.isLetterOrDigit(codePoint)) break;
            start -= Character.charCount(codePoint);
        }
        return start;
    }

    private static boolean endsWithIgnoreCase(String value, String suffix) {
        if (value == null || suffix == null || suffix.length() > value.length()) return false;
        return value.regionMatches(true, value.length() - suffix.length(), suffix, 0, suffix.length());
    }

    /**
     * Called after Gboard's native auto-correction settings preferences load.
     * Adds one preference to the existing settings screen.
     */
    public static void attachSettingsPreference(final Object fragment) {
        if (fragment == null) return;

        try {
            Context context = getFragmentContext(fragment);
            if (context == null) context = resolveApplicationContext();
            if (context == null) return;
            applicationContext = context.getApplicationContext() != null
                    ? context.getApplicationContext() : context;
            shortcutCache = null;

            Method getScreen = findMethod(fragment.getClass(), "getPreferenceScreen");
            if (getScreen == null) return;
            Object screen = getScreen.invoke(fragment);
            if (screen == null) return;

            Class<?> preferenceClass = Class.forName("androidx.preference.Preference");
            Method findPreference = findMethod(screen.getClass(), "findPreference", String.class);
            if (findPreference != null
                    && findPreference.invoke(screen, PREFERENCE_KEY) != null) {
                return;
            }

            Constructor<?> constructor = preferenceClass.getConstructor(Context.class);
            Object preference = constructor.newInstance(context);
            preferenceClass.getMethod("setKey", String.class).invoke(preference, PREFERENCE_KEY);
            preferenceClass.getMethod("setTitle", CharSequence.class)
                    .invoke(preference, "Atalhos de abreviações");
            preferenceClass.getMethod("setSummary", CharSequence.class)
                    .invoke(preference,
                            "Edite abreviações que serão expandidas automaticamente ao pressionar espaço.");

            Class<?> clickListenerClass = Class.forName(
                    "androidx.preference.Preference$OnPreferenceClickListener");
            Object clickListener = Proxy.newProxyInstance(
                    clickListenerClass.getClassLoader(),
                    new Class<?>[] { clickListenerClass },
                    new InvocationHandler() {
                        @Override
                        public Object invoke(Object proxy, Method method, Object[] args) {
                            if ("onPreferenceClick".equals(method.getName())) {
                                openShortcutEditor(applicationContext);
                                return Boolean.TRUE;
                            }
                            return Boolean.FALSE;
                        }
                    });
            preferenceClass.getMethod("setOnPreferenceClickListener", clickListenerClass)
                    .invoke(preference, clickListener);

            Method addPreference = findMethod(screen.getClass(), "addPreference", preferenceClass);
            if (addPreference == null) {
                throw new NoSuchMethodException("PreferenceGroup.addPreference(Preference)");
            }
            addPreference.invoke(screen, preference);
        } catch (Throwable error) {
            android.util.Log.w(TAG, "Could not add the shortcut editor to Gboard settings.", error);
        }
    }

    private static void openShortcutEditor(final Context context) {
        if (context == null) return;

        final EditText editor = new EditText(context);
        editor.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        editor.setGravity(Gravity.TOP | Gravity.START);
        editor.setMinLines(7);
        editor.setMaxLines(12);
        editor.setText(formatMappings(getShortcuts(context)));
        editor.setSelection(editor.length());

        AlertDialog.Builder builder = new AlertDialog.Builder(context);
        builder.setTitle("Abreviações personalizadas");
        builder.setMessage("Uma por linha, no formato: abreviação = texto completo");
        builder.setView(editor);
        builder.setPositiveButton("Salvar", new DialogInterface.OnClickListener() {
            @Override
            public void onClick(DialogInterface dialog, int which) {
                saveMappings(context, editor.getText().toString());
            }
        });
        builder.setNegativeButton("Cancelar", null);
        final AlertDialog dialog = builder.create();
        dialog.setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override
            public void onDismiss(DialogInterface dismissed) {
                shortcutEditorVisible = false;
            }
        });
        shortcutEditorVisible = true;
        try {
            dialog.show();
        } catch (Throwable error) {
            shortcutEditorVisible = false;
            throw error;
        }
    }

    private static String formatMappings(Map<String, String> mappings) {
        StringBuilder builder = new StringBuilder();
        for (Map.Entry<String, String> entry : mappings.entrySet()) {
            if (builder.length() > 0) builder.append('\n');
            builder.append(entry.getKey()).append(" = ").append(entry.getValue());
        }
        return builder.toString();
    }

    private static void saveMappings(Context context, String input) {
        LinkedHashMap<String, String> parsed = parseMappings(input);
        String serialized = formatMappings(parsed);
        SharedPreferences preferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        preferences.edit().putString(PREFS_KEY, serialized).apply();

        LinkedHashMap<String, String> combined = defaultMappings();
        combined.putAll(parsed);
        shortcutCache = combined;
    }

    private static Map<String, String> getShortcuts(Context context) {
        Map<String, String> cached = shortcutCache;
        if (cached != null) return cached;

        synchronized (ShortcutExpansionRuntime.class) {
            if (shortcutCache != null) return shortcutCache;

            LinkedHashMap<String, String> combined = defaultMappings();
            if (context != null) {
                try {
                    SharedPreferences preferences = context.getSharedPreferences(
                            PREFS_NAME, Context.MODE_PRIVATE);
                    String stored = preferences.getString(PREFS_KEY, "");
                    combined.putAll(parseMappings(stored));
                } catch (Throwable error) {
                    android.util.Log.w(TAG, "Could not load saved shortcut mappings.", error);
                }
            }
            shortcutCache = combined;
            return combined;
        }
    }

    private static LinkedHashMap<String, String> defaultMappings() {
        LinkedHashMap<String, String> defaults = new LinkedHashMap<>();
        defaults.put("vc", "você");
        defaults.put("dnv", "de novo");
        return defaults;
    }

    private static LinkedHashMap<String, String> parseMappings(String input) {
        LinkedHashMap<String, String> parsed = new LinkedHashMap<>();
        if (input == null || input.isEmpty()) return parsed;

        String[] lines = input.split("\\r?\\n");
        for (String rawLine : lines) {
            String line = rawLine.trim();
            if (line.isEmpty() || line.startsWith("#")) continue;

            int separator = line.indexOf('=');
            if (separator <= 0 || separator >= line.length() - 1) continue;

            String shortcut = line.substring(0, separator).trim().toLowerCase(Locale.ROOT);
            String expansion = line.substring(separator + 1).trim();
            if (!isValidShortcut(shortcut) || expansion.isEmpty()) continue;
            if (shortcut.length() > 32 || expansion.length() > 120) continue;

            parsed.put(shortcut, expansion);
            if (parsed.size() >= 200) break;
        }
        return parsed;
    }

    private static boolean isValidShortcut(String shortcut) {
        if (shortcut == null || shortcut.isEmpty()) return false;
        boolean hasLetter = false;
        for (int offset = 0; offset < shortcut.length();) {
            int codePoint = shortcut.codePointAt(offset);
            if (!Character.isLetterOrDigit(codePoint)) return false;
            if (Character.isLetter(codePoint)) hasLetter = true;
            offset += Character.charCount(codePoint);
        }
        return hasLetter;
    }

    private static boolean isSentenceStart(String prefix) {
        if (prefix == null || prefix.isEmpty()) return true;

        int offset = prefix.length();
        while (offset > 0) {
            int codePoint = prefix.codePointBefore(offset);
            if (!Character.isWhitespace(codePoint)) {
                return codePoint == '.' || codePoint == '!' || codePoint == '?'
                        || codePoint == '\n' || codePoint == '\r';
            }
            offset -= Character.charCount(codePoint);
        }
        return true;
    }

    private static String adjustInitialCase(String phrase, boolean sentenceStart) {
        if (phrase.isEmpty()) return phrase;
        int first = phrase.codePointAt(0);
        int length = Character.charCount(first);
        String initial = phrase.substring(0, length);
        String adjusted = sentenceStart
                ? initial.toUpperCase(Locale.ROOT)
                : initial.toLowerCase(Locale.ROOT);
        return adjusted + phrase.substring(length);
    }

    private static Context getFragmentContext(Object fragment) {
        try {
            Method getContext = findMethod(fragment.getClass(), "getContext");
            if (getContext != null) {
                Object context = getContext.invoke(fragment);
                if (context instanceof Context) return (Context) context;
            }
            Method getActivity = findMethod(fragment.getClass(), "getActivity");
            if (getActivity != null) {
                Object context = getActivity.invoke(fragment);
                if (context instanceof Context) return (Context) context;
            }
        } catch (Throwable error) {
            android.util.Log.w(TAG, "Could not get the settings context.", error);
        }
        return null;
    }

    private static Context resolveApplicationContext() {
        Context cached = applicationContext;
        if (cached != null) return cached;

        try {
            Class<?> activityThread = Class.forName("android.app.ActivityThread");
            Method currentApplication = activityThread.getDeclaredMethod("currentApplication");
            currentApplication.setAccessible(true);
            Object app = currentApplication.invoke(null);
            if (app instanceof Context) {
                Context context = (Context) app;
                Context appContext = context.getApplicationContext();
                applicationContext = appContext != null ? appContext : context;
                return applicationContext;
            }
        } catch (Throwable error) {
            android.util.Log.d(TAG, "Application context is not available yet.", error);
        }
        return null;
    }

    private static Object readField(Object instance, String name) throws Exception {
        if (instance == null) return null;
        Field field = findField(instance.getClass(), name);
        if (field == null) throw new NoSuchFieldException(instance.getClass().getName() + "." + name);
        return field.get(instance);
    }

    private static Field findField(Class<?> start, String name) {
        for (Class<?> type = start; type != null; type = type.getSuperclass()) {
            try {
                Field field = type.getDeclaredField(name);
                field.setAccessible(true);
                return field;
            } catch (NoSuchFieldException ignored) {
                // Continue through the class hierarchy.
            } catch (Throwable error) {
                android.util.Log.w(TAG, "Could not access field " + name, error);
                return null;
            }
        }
        return null;
    }

    private static Method findMethod(Class<?> start, String name, Class<?>... parameters) {
        for (Class<?> type = start; type != null; type = type.getSuperclass()) {
            try {
                Method method = type.getDeclaredMethod(name, parameters);
                method.setAccessible(true);
                return method;
            } catch (NoSuchMethodException ignored) {
                // Continue through the class hierarchy.
            } catch (Throwable error) {
                android.util.Log.w(TAG, "Could not access method " + name, error);
                return null;
            }
        }
        return null;
    }
}
