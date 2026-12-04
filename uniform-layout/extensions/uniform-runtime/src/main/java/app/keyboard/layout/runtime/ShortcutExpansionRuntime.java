package app.keyboard.layout.runtime;

import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.SharedPreferences;
import android.text.InputType;
import android.util.Log;
import android.view.Gravity;
import android.view.inputmethod.InputConnection;
import android.widget.EditText;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Portuguese shortcut expansion for Gboard 18.5.4.
 *
 * The commit hook is Loxx.t(CharSequence, int), which the target DEX routes
 * to InputConnection.commitText. Loxx.gg(int) reads the real text before
 * the cursor through Gboard's InputConnection adapter.
 *
 * Settings are inserted into AutoCorrectionSettingsFragment's loaded
 * PreferenceScreen. The Preference library in this Gboard build is R8-shrunk,
 * so this runtime uses the actual method/field names found in its DEX.
 */
public final class ShortcutExpansionRuntime {
    private static final String TAG = "GboardShortcutExpansion";

    private static final String PREFS_KEY = "shortcut_mappings";
    private static final String ENABLED_KEY = "shortcut_expansion_enabled";
    private static final String CATEGORY_KEY = "gboard_custom_shortcuts_category";
    private static final String MANAGE_KEY = "gboard_custom_shortcuts_manage";

    private static volatile Map<String, String> shortcutCache;
    private static volatile boolean shortcutEditorVisible;
    private static volatile WeakReference<Context> settingsContext =
            new WeakReference<>(null);

    private ShortcutExpansionRuntime() {}

    /**
     * Called before the native commitText gateway.
     *
     * A single trailing space keeps the existing behavior. A trailing comma,
     * period, exclamation mark, or question mark also triggers expansion;
     * punctuation is committed immediately after the expanded phrase, with
     * no extra space added.
     */
    public static CharSequence expandBeforeCommit(Object connection, CharSequence text) {
        if (text == null || connection == null || shortcutEditorVisible) return text;

        String commit = text.toString();
        if (commit.isEmpty()) return text;

        String separator;
        String commitContent;
        int contentEnd = trimTrailingWhitespaceStart(commit);

        if (contentEnd < commit.length()) {
            // Preserve the original one-whitespace trigger, but give punctuation
            // precedence when Gboard commits punctuation together with a space.
            String trailingWhitespace = commit.substring(contentEnd);
            int punctuationEnd = contentEnd;
            int punctuationCodePoint = punctuationEnd > 0
                    ? commit.codePointBefore(punctuationEnd)
                    : -1;

            if (isExpansionPunctuation(punctuationCodePoint)) {
                int punctuationStart = punctuationEnd
                        - Character.charCount(punctuationCodePoint);
                separator = commit.substring(punctuationStart, punctuationEnd);
                commitContent = commit.substring(0, punctuationStart);
            } else {
                if (trailingWhitespace.length() != 1) return text;
                separator = trailingWhitespace;
                commitContent = commit.substring(0, contentEnd);
            }
        } else {
            int punctuationCodePoint = commit.codePointBefore(commit.length());
            if (!isExpansionPunctuation(punctuationCodePoint)) return text;

            int punctuationStart = commit.length()
                    - Character.charCount(punctuationCodePoint);
            separator = commit.substring(punctuationStart);
            commitContent = commit.substring(0, punctuationStart);
        }

        try {
            Context context = settingsContext.get();
            if (context == null) context = resolveApplicationContext();
            if (context == null || !isExpansionEnabled(context)) return text;

            Map<String, String> shortcuts = getShortcuts(context);
            if (shortcuts.isEmpty()) return text;

            // Prefer the real Android InputConnection at the native commitText
            // boundary. The older Gboard adapter remains supported as a fallback.
            CharSequence rawBefore = readTextBeforeCursor(connection);
            String before = rawBefore == null ? "" : rawBefore.toString();
            int beforeEnd = trimTrailingWhitespaceStart(before);
            String beforeWithoutTrailingSpace = before.substring(0, beforeEnd);

            int beforeTokenStart = lastTokenStart(beforeWithoutTrailingSpace);
            String tokenFromBefore =
                    beforeWithoutTrailingSpace.substring(beforeTokenStart);

            int commitTokenStart = lastTokenStart(commitContent);
            String tokenFromCommit = commitContent.substring(commitTokenStart);
            boolean tokenIsInCommit = !tokenFromCommit.isEmpty();

            String token = tokenIsInCommit ? tokenFromCommit : tokenFromBefore;
            if (token.isEmpty()) return text;

            String expansion = shortcuts.get(token.toLowerCase(Locale.ROOT));
            if (expansion == null || expansion.trim().isEmpty()) return text;

            String sentenceContext;
            String prefixToCommit;

            if (tokenIsInCommit) {
                String commitPrefix = commitContent.substring(0, commitTokenStart);
                if (!tokenFromBefore.isEmpty()
                        && tokenFromBefore.equalsIgnoreCase(token)) {
                    sentenceContext =
                            beforeWithoutTrailingSpace.substring(0, beforeTokenStart);
                } else {
                    sentenceContext = beforeWithoutTrailingSpace;
                }
                prefixToCommit = commitPrefix;
            } else {
                sentenceContext =
                        beforeWithoutTrailingSpace.substring(0, beforeTokenStart);
                // Usually empty (the commit contains only the separator), but
                // preserve any prefix Gboard included in the same commit.
                prefixToCommit = commitContent;
            }

            boolean sentenceStart = isSentenceStart(sentenceContext);
            String adjusted = adjustInitialCase(expansion.trim(), sentenceStart);

            // When the shortcut is already before the cursor, delete that exact
            // token before committing the expansion. This prevents "vc você"
            // and also replaces the token when punctuation is the trigger.
            if (!tokenIsInCommit) {
                if (!(connection instanceof InputConnection)) {
                    Log.w(TAG, "Cannot safely replace shortcut: connection is not an InputConnection.");
                    return text;
                }

                boolean deleted = ((InputConnection) connection)
                        .deleteSurroundingText(token.length(), 0);
                if (!deleted) {
                    Log.w(TAG, "InputConnection refused deletion of shortcut '" + token + "'.");
                    return text;
                }
                Log.i(TAG, "Deleted shortcut token '" + token + "' before expansion.");
            }

            // separator is exactly one space for the original trigger, or the
            // punctuation character itself. Punctuation never gains a space.
            String result = prefixToCommit + adjusted + separator;
            Log.i(TAG, "Expanded shortcut '" + token + "' to '" + adjusted
                    + "' using separator '" + separator + "'.");
            return result;
        } catch (Throwable error) {
            Log.w(TAG, "Shortcut expansion skipped; native commit remains unchanged.", error);
            return text;
        }
    }

    private static CharSequence readTextBeforeCursor(Object connection) throws Exception {
        if (connection instanceof InputConnection) {
            return ((InputConnection) connection).getTextBeforeCursor(256, 0);
        }

        Method getBeforeCursor = findMethod(
                connection.getClass(), "gg", int.class);
        if (getBeforeCursor != null) {
            Object value = getBeforeCursor.invoke(connection, 256);
            return value instanceof CharSequence ? (CharSequence) value : null;
        }

        Log.w(TAG, "No supported getTextBeforeCursor method on "
                + connection.getClass().getName());
        return null;
    }

    private static int trimTrailingWhitespaceStart(String value) {
        int end = value.length();
        while (end > 0) {
            int codePoint = value.codePointBefore(end);
            if (!Character.isWhitespace(codePoint) && codePoint != 0x00A0) break;
            end -= Character.charCount(codePoint);
        }
        return end;
    }

    private static boolean isExpansionPunctuation(int codePoint) {
        return codePoint == ',' || codePoint == '.' || codePoint == '!'
                || codePoint == '?';
    }

    /**
     * CommonPreferenceFragment.az(PreferenceScreen) is called after the XML
     * preferences are loaded. Add the controls only to Text correction.
     */
    public static void attachSettingsPreference(final Object fragment, Object screen) {
        if (fragment == null || screen == null) return;
        if (!"com.google.android.apps.inputmethod.latin.preference.AutoCorrectionSettingsFragment"
                .equals(fragment.getClass().getName())) {
            return;
        }

        try {
            Context context = getFragmentContext(fragment);
            if (context == null) {
                Log.w(TAG, "Text correction settings context is unavailable.");
                return;
            }

            settingsContext = new WeakReference<>(context);

            // PreferenceGroup.l(CharSequence) is findPreference in this
            // R8-shrunk AndroidX build. Prevent duplicate insertion.
            Method findPreference = findMethod(
                    screen.getClass(), "l", CharSequence.class);
            if (findPreference != null
                    && findPreference.invoke(screen, CATEGORY_KEY) != null) {
                return;
            }

            Class<?> preferenceClass = Class.forName("androidx.preference.Preference");
            Class<?> categoryClass = Class.forName("androidx.preference.PreferenceCategory");

            Object category = categoryClass.getConstructor(Context.class).newInstance(context);
            setPreferenceKey(category, CATEGORY_KEY);
            setPreferenceTitle(category, "Atalhos personalizados");

            // PreferenceGroup.an(Preference) is addPreference in this DEX.
            addPreference(screen, preferenceClass, category);

            // SwitchPreferenceCompat inherits TwoStatePreference.k(boolean),
            // and persists to the same package_preferences file read by this runtime.
            Class<?> switchClass = Class.forName(
                    "androidx.preference.SwitchPreferenceCompat");
            Object enabled = switchClass.getConstructor(Context.class).newInstance(context);
            setPreferenceKey(enabled, ENABLED_KEY);
            setPreferenceTitle(enabled, "Ativar expansão automática");
            setPreferenceSummary(enabled, "Ligado por padrão. Expande abreviações ao pressionar espaço ou pontuação.");
            installChangeListener(enabled, context);
            addPreference(category, preferenceClass, enabled);

            Method setChecked = findMethod(switchClass, "k", boolean.class);
            if (setChecked == null) {
                throw new NoSuchMethodException("TwoStatePreference.k(boolean)");
            }
            setChecked.invoke(enabled, isExpansionEnabled(context));

            // Use a normal Preference with its native click callback. The
            // callback interface is Lchq; and the listener field is Preference.o.
            Object manage = preferenceClass.getConstructor(Context.class).newInstance(context);
            setPreferenceKey(manage, MANAGE_KEY);
            setPreferenceTitle(manage, "Gerenciar abreviações");
            setPreferenceSummary(manage, "Editar vc = você, dnv = de novo e adicionar outras regras.");

            installClickListener(manage, context);
            addPreference(category, preferenceClass, manage);

            Log.i(TAG, "Shortcut controls added to Gboard > Text correction.");
        } catch (Throwable error) {
            Log.e(TAG, "Could not add shortcut controls to Text correction.", error);
        }
    }

    private static void installChangeListener(
            final Object preference, final Context context) throws Exception {
        final Class<?> listenerClass = Class.forName("chp");
        Object listener = Proxy.newProxyInstance(
                listenerClass.getClassLoader(),
                new Class<?>[] { listenerClass },
                new InvocationHandler() {
                    @Override
                    public Object invoke(Object proxy, Method method, Object[] args) {
                        if ("i".equals(method.getName()) && args != null && args.length == 1) {
                            saveExpansionEnabled(context, Boolean.TRUE.equals(args[0]));
                            return Boolean.TRUE;
                        }
                        if ("hashCode".equals(method.getName())) {
                            return System.identityHashCode(proxy);
                        }
                        if ("equals".equals(method.getName())) {
                            return args != null && args.length == 1 && proxy == args[0];
                        }
                        if ("toString".equals(method.getName())) {
                            return "GboardShortcutEnabledChangeListener";
                        }
                        return Boolean.FALSE;
                    }
                });

        Field changeListener = findField(preference.getClass(), "n");
        if (changeListener == null) {
            throw new NoSuchFieldException("Preference.n (OnPreferenceChangeListener)");
        }
        changeListener.set(preference, listener);
    }

    private static void installClickListener(final Object preference, final Context context)
            throws Exception {
        final Class<?> listenerClass = Class.forName("chq");
        Object listener = Proxy.newProxyInstance(
                listenerClass.getClassLoader(),
                new Class<?>[] { listenerClass },
                new InvocationHandler() {
                    @Override
                    public Object invoke(Object proxy, Method method, Object[] args) {
                        if ("b".equals(method.getName())) {
                            Context activeContext = settingsContext.get();
                            openShortcutEditor(activeContext != null ? activeContext : context);
                            return Boolean.TRUE;
                        }
                        if ("hashCode".equals(method.getName())) {
                            return System.identityHashCode(proxy);
                        }
                        if ("equals".equals(method.getName())) {
                            return args != null && args.length == 1 && proxy == args[0];
                        }
                        if ("toString".equals(method.getName())) {
                            return "GboardShortcutPreferenceClickListener";
                        }
                        return Boolean.FALSE;
                    }
                });

        Field clickListener = findField(preference.getClass(), "o");
        if (clickListener == null) {
            throw new NoSuchFieldException("Preference.o (OnPreferenceClickListener)");
        }
        clickListener.set(preference, listener);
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
        builder.setMessage("Uma regra por linha: abreviação = texto completo");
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
            Log.e(TAG, "Could not open shortcut editor.", error);
        }
    }

    private static void setPreferenceKey(Object preference, String key) throws Exception {
        invokePreferenceMethod(preference, "P", String.class, key);
    }

    private static void setPreferenceTitle(Object preference, String title) throws Exception {
        invokePreferenceMethod(preference, "V", CharSequence.class, title);
    }

    private static void setPreferenceSummary(Object preference, String summary) throws Exception {
        invokePreferenceMethod(preference, "n", CharSequence.class, summary);
    }

    private static void invokePreferenceMethod(
            Object preference, String methodName, Class<?> parameterType, Object value)
            throws Exception {
        Method method = findMethod(preference.getClass(), methodName, parameterType);
        if (method == null) {
            throw new NoSuchMethodException(
                    preference.getClass().getName() + "." + methodName);
        }
        method.invoke(preference, value);
    }

    private static void addPreference(
            Object group, Class<?> preferenceClass, Object preference) throws Exception {
        Method add = findMethod(group.getClass(), "an", preferenceClass);
        if (add == null) {
            throw new NoSuchMethodException("PreferenceGroup.an(Preference)");
        }
        add.invoke(group, preference);
    }

    private static boolean isExpansionEnabled(Context context) {
        return getPreferenceFile(context).getBoolean(ENABLED_KEY, true);
    }

    private static void saveExpansionEnabled(Context context, boolean enabled) {
        getPreferenceFile(context).edit()
                .putBoolean(ENABLED_KEY, enabled)
                .apply();
    }

    private static Map<String, String> getShortcuts(Context context) {
        Map<String, String> cached = shortcutCache;
        if (cached != null) return cached;

        synchronized (ShortcutExpansionRuntime.class) {
            if (shortcutCache != null) return shortcutCache;

            String stored = getPreferenceFile(context).getString(PREFS_KEY, null);
            shortcutCache = stored == null
                    ? defaultMappings()
                    : parseMappings(stored);
            return shortcutCache;
        }
    }

    private static SharedPreferences getPreferenceFile(Context context) {
        // Confirmed from Lcie.<init>: Gboard's AndroidX PreferenceManager uses
        // context.getPackageName() + "_preferences".
        return context.getSharedPreferences(
                context.getPackageName() + "_preferences", Context.MODE_PRIVATE);
    }

    private static void saveMappings(Context context, String input) {
        LinkedHashMap<String, String> parsed = parseMappings(input);
        getPreferenceFile(context).edit()
                .putString(PREFS_KEY, formatMappings(parsed))
                .apply();
        shortcutCache = parsed;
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

        String[] lines = input.split("[;\\r\\n]+");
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

    private static String formatMappings(Map<String, String> mappings) {
        StringBuilder builder = new StringBuilder();
        for (Map.Entry<String, String> entry : mappings.entrySet()) {
            if (builder.length() > 0) builder.append('\n');
            builder.append(entry.getKey()).append(" = ").append(entry.getValue());
        }
        return builder.toString();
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
        return value.regionMatches(
                true, value.length() - suffix.length(), suffix, 0, suffix.length());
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
            // CommonPreferenceFragment inherits Lad.x(), the Gboard context accessor.
            Method getGboardContext = findMethod(fragment.getClass(), "x");
            if (getGboardContext != null) {
                Object context = getGboardContext.invoke(fragment);
                if (context instanceof Context) return (Context) context;
            }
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
            Log.w(TAG, "Could not get the Text correction settings context.", error);
        }
        return null;
    }

    private static Context resolveApplicationContext() {
        try {
            Class<?> activityThread = Class.forName("android.app.ActivityThread");
            Method currentApplication =
                    activityThread.getDeclaredMethod("currentApplication");
            currentApplication.setAccessible(true);
            Object app = currentApplication.invoke(null);
            if (app instanceof Context) {
                Context context = (Context) app;
                Context appContext = context.getApplicationContext();
                return appContext != null ? appContext : context;
            }
        } catch (Throwable error) {
            Log.d(TAG, "Application context is not available yet.", error);
        }
        return null;
    }

    private static Object readField(Object instance, String name) throws Exception {
        Field field = findField(instance.getClass(), name);
        if (field == null) {
            throw new NoSuchFieldException(instance.getClass().getName() + "." + name);
        }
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
                Log.w(TAG, "Could not access field " + name, error);
                return null;
            }
        }
        return null;
    }

    private static Method findMethod(
            Class<?> start, String name, Class<?>... parameterTypes) {
        for (Class<?> type = start; type != null; type = type.getSuperclass()) {
            try {
                Method method = type.getDeclaredMethod(name, parameterTypes);
                method.setAccessible(true);
                return method;
            } catch (NoSuchMethodException ignored) {
                // Continue through the class hierarchy.
            } catch (Throwable error) {
                Log.w(TAG, "Could not access method " + name, error);
                return null;
            }
        }
        return null;
    }
}
