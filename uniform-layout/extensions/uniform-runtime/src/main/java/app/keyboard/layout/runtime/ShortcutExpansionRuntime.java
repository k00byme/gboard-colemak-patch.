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
    private static final String ENABLED_KEY = "shortcut_expansion_enabled";
    private static final String CATEGORY_KEY = "gboard_custom_shortcuts_category";
    private static final String MANAGE_KEY = "gboard_custom_shortcuts_manage";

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
        if (shortcutEditorVisible || connection == null) return text;

        String commit = text.toString();
        if (commit.isEmpty() || commit.charAt(commit.length() - 1) != ' '
                || (commit.length() > 1 && commit.charAt(commit.length() - 2) == ' ')) {
            return text;
        }

        try {
            Context context = resolveApplicationContext();
            if (context == null || !isExpansionEnabled(context)) return text;

            Map<String, String> shortcuts = getShortcuts(context);
            if (shortcuts.isEmpty()) return text;

            // Loxx implements Gboard's InputConnection-like adapter. Its gg(int)
            // method is the real getTextBeforeCursor bridge; field "a" is only
            // the async dispatcher and must not be used as the editor connection.
            Method getBeforeCursor = findMethod(connection.getClass(), "gg", int.class);
            if (getBeforeCursor == null) return text;

            Object rawBefore = getBeforeCursor.invoke(connection, 256);
            String before = rawBefore instanceof CharSequence
                    ? rawBefore.toString() : "";

            // Depending on the caller, Gboard may commit only " " while the
            // abbreviation is composing, or commit "abbr " as one sequence.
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
            String prefixToCommit;
            if (tokenIsInCommit) {
                String commitPrefix = commitContent.substring(0, commitTokenStart);
                if (endsWithIgnoreCase(before, token)) {
                    // The composing abbreviation is already visible before the cursor.
                    // Keep its preceding sentence context, but don't duplicate it.
                    sentenceContext = before.substring(0, before.length() - token.length());
                    prefixToCommit = "";
                } else {
                    sentenceContext = before;
                    if (!commitPrefix.isEmpty() && !endsWithIgnoreCase(before, commitPrefix)) {
                        sentenceContext += commitPrefix;
                    }
                    prefixToCommit = commitPrefix;
                }
            } else {
                sentenceContext = before.substring(0, beforeTokenStart);
                prefixToCommit = "";
            }

            boolean sentenceStart = isSentenceStart(sentenceContext);
            String adjusted = adjustInitialCase(expansion.trim(), sentenceStart);

            // Replace the current composing text through the original native commit path.
            return prefixToCommit + adjusted + " ";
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
            Method findPreference = findMethod(screen.getClass(), "findPreference", CharSequence.class);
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

    /**
     * Called with the actual PreferenceScreen from CommonPreferenceFragment.az().
     * The editor controls are inserted under Gboard > Text correction.
     */
    public static void attachSettingsPreference(final Object fragment, Object screen) {
        if (fragment == null || screen == null) return;

        // CommonPreferenceFragment is shared by many settings pages. Add this
        // category only to the real AutoCorrectionSettingsFragment.
        if (!"com.google.android.apps.inputmethod.latin.preference.AutoCorrectionSettingsFragment"
                .equals(fragment.getClass().getName())) {
            return;
        }

        try {
            Context context = getFragmentContext(fragment);
            if (context == null) return;
            Context appContext = context.getApplicationContext();
            applicationContext = appContext != null ? appContext : context;
            shortcutCache = null;

            Class<?> preferenceClass = Class.forName("androidx.preference.Preference");
            Method findPreference = findMethod(screen.getClass(), "findPreference", String.class);
            if (findPreference != null
                    && findPreference.invoke(screen, CATEGORY_KEY) != null) {
                return;
            }

            Class<?> categoryClass = Class.forName("androidx.preference.PreferenceCategory");
            Object category = categoryClass.getConstructor(Context.class).newInstance(context);
            preferenceClass.getMethod("setKey", String.class).invoke(category, CATEGORY_KEY);
            preferenceClass.getMethod("setTitle", CharSequence.class)
                    .invoke(category, "Atalhos personalizados");

            Method addToScreen = findMethod(screen.getClass(), "addPreference", preferenceClass);
            if (addToScreen == null) {
                throw new NoSuchMethodException("PreferenceScreen.addPreference(Preference)");
            }
            addToScreen.invoke(screen, category);

            // Expansion is ON by default; the switch is explicit and persists
            // independently from Gboard's own correction switches.
            Class<?> switchClass = Class.forName("androidx.preference.SwitchPreferenceCompat");
            Object enabled = switchClass.getConstructor(Context.class).newInstance(context);
            preferenceClass.getMethod("setKey", String.class).invoke(enabled, ENABLED_KEY);
            preferenceClass.getMethod("setPersistent", boolean.class).invoke(enabled, false);
            switchClass.getMethod("setChecked", boolean.class)
                    .invoke(enabled, isExpansionEnabled(context));
            preferenceClass.getMethod("setTitle", CharSequence.class)
                    .invoke(enabled, "Ativar expansão automática");
            preferenceClass.getMethod("setSummary", CharSequence.class)
                    .invoke(enabled, "Ativado por padrão. Substitui abreviações ao pressionar espaço.");

            Class<?> changeListenerClass = Class.forName(
                    "androidx.preference.Preference$OnPreferenceChangeListener");
            Object changeListener = Proxy.newProxyInstance(
                    changeListenerClass.getClassLoader(),
                    new Class<?>[] { changeListenerClass },
                    new InvocationHandler() {
                        @Override
                        public Object invoke(Object proxy, Method method, Object[] args) {
                            if ("onPreferenceChange".equals(method.getName())
                                    && args != null && args.length > 1) {
                                saveExpansionEnabled(context, Boolean.TRUE.equals(args[1]));
                                return Boolean.TRUE;
                            }
                            return Boolean.FALSE;
                        }
                    });
            preferenceClass.getMethod("setOnPreferenceChangeListener", changeListenerClass)
                    .invoke(enabled, changeListener);
            Method addToCategory = findMethod(category.getClass(), "addPreference", preferenceClass);
            if (addToCategory == null) {
                throw new NoSuchMethodException("PreferenceCategory.addPreference(Preference)");
            }
            addToCategory.invoke(category, enabled);

            Object manage = preferenceClass.getConstructor(Context.class).newInstance(context);
            preferenceClass.getMethod("setKey", String.class).invoke(manage, MANAGE_KEY);
            preferenceClass.getMethod("setTitle", CharSequence.class)
                    .invoke(manage, "Gerenciar abreviações");
            preferenceClass.getMethod("setSummary", CharSequence.class)
                    .invoke(manage, "Editar vc = você, dnv = de novo e adicionar novas regras.");

            Class<?> clickListenerClass = Class.forName(
                    "androidx.preference.Preference$OnPreferenceClickListener");
            Object clickListener = Proxy.newProxyInstance(
                    clickListenerClass.getClassLoader(),
                    new Class<?>[] { clickListenerClass },
                    new InvocationHandler() {
                        @Override
                        public Object invoke(Object proxy, Method method, Object[] args) {
                            if ("onPreferenceClick".equals(method.getName())) {
                                openShortcutEditor(context);
                                return Boolean.TRUE;
                            }
                            return Boolean.FALSE;
                        }
                    });
            preferenceClass.getMethod("setOnPreferenceClickListener", clickListenerClass)
                    .invoke(manage, clickListener);
            addToCategory.invoke(category, manage);

            LogInfo("Shortcut settings attached to the Text correction screen.");
        } catch (Throwable error) {
            android.util.Log.w(TAG, "Could not add the shortcut controls to Text correction settings.", error);
        }
    }

    private static boolean isExpansionEnabled(Context context) {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(ENABLED_KEY, true);
    }

    private static void saveExpansionEnabled(Context context, boolean enabled) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit().putBoolean(ENABLED_KEY, enabled).apply();
    }

    private static void LogInfo(String message) {
        android.util.Log.i(TAG, message);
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
