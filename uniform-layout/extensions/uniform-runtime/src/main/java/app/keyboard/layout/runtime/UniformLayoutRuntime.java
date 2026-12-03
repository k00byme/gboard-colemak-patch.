package app.keyboard.layout.runtime;

import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Keeps the physical QWERTY key slots untouched.
 *
 * The original SoftKeyDef objects are reassigned between the existing
 * SoftKeyView instances. A SoftKeyDef carries both the rendered key label
 * and the native key actions, so the visible glyph and emitted character
 * remain paired without moving, resizing, or rebuilding any key view.
 */
public final class UniformLayoutRuntime {
    private static final String TAG = "GboardKeyRemap";
    private static final String SOFT_KEY_CLASS =
            "com.google.android.libraries.inputmethod.widgets.SoftKeyView";
    private static final String SOFT_KEY_DEF_CLASS =
            "com.google.android.libraries.inputmethod.metadata.SoftKeyDef";

    private static final String[] ORIGINAL_QWERTY_ROWS = {
            "qwertyuiop",
            "asdfghjkl",
            "zxcvbnm"
    };

    private static final String[] TARGET_LABEL_ROWS = {
            "qfpzwglduh",
            "asryjneio",
            "tcxvbkm"
    };

    private static final WeakHashMap<View, Boolean> PENDING = new WeakHashMap<>();
    private static final WeakHashMap<View, Boolean> APPLYING = new WeakHashMap<>();
    // For each physical key view, remember the native definition that belongs
    // there. The native setter hook consults this map whenever Gboard rebinds a key.
    private static final WeakHashMap<View, Object> TARGET_DEFINITIONS_BY_VIEW =
            new WeakHashMap<>();

    // SoftKeyDef instances are native immutable definitions, indexed by glyph.
    // The cache survives keyboard-view recreation for the lifetime of the IME process.
    private static final Map<Character, Object> ORIGINAL_DEFINITIONS = new HashMap<>();

    private UniformLayoutRuntime() {}

    /** Injected after SoftKeyboardView.onLayout returns. */
    public static void afterLayout(View keyboard) {
        try {
            if (!(keyboard instanceof ViewGroup)) return;
            final ViewGroup root = (ViewGroup) keyboard;

            // Once all 26 views already carry their target definitions, leave
            // them alone. Reassigning all SoftKeyDefs on every onLayout cycle
            // can reset Gboard's live shift/auto-capitalization state.
            if (isAlreadyRemapped(root)) return;

            if (Boolean.TRUE.equals(PENDING.get(root))
                    || Boolean.TRUE.equals(APPLYING.get(root))) {
                return;
            }

            PENDING.put(root, Boolean.TRUE);
            boolean queued = root.post(() -> {
                PENDING.remove(root);
                if (Boolean.TRUE.equals(APPLYING.get(root))) {
                    return;
                }

                APPLYING.put(root, Boolean.TRUE);
                try {
                    applyNativeDefinitions(root);
                } catch (Throwable error) {
                    Log.e(TAG, "Could not apply the visual/action key map.", error);
                } finally {
                    APPLYING.remove(root);
                }
            });

            if (!queued) PENDING.remove(root);
        } catch (Throwable error) {
            Log.e(TAG, "Post-layout callback failed safely.", error);
        }
    }

    private static boolean applyNativeDefinitions(ViewGroup root) throws Exception {
        ArrayList<View> keyViews = new ArrayList<>();
        collectSoftKeys(root, keyViews);

        ArrayList<Row> rows = buildRows(root, keyViews);
        if (rows == null) return false;

        String[] currentRows = new String[rows.size()];
        for (int rowIndex = 0; rowIndex < rows.size(); rowIndex++) {
            currentRows[rowIndex] = rowLetters(rows.get(rowIndex));
        }

        // Only touch the primary Latin QWERTY keyboard or this patch's own
        // remapped version. Other arrangements and symbol pages are ignored.
        boolean originalQwerty = matchesRows(currentRows, ORIGINAL_QWERTY_ROWS);
        boolean alreadyRemapped = matchesRows(currentRows, TARGET_LABEL_ROWS);

        // The setter hook below handles an individual native rebind. Do not
        // reassign all 26 definitions when this same set of views is already
        // mapped; doing so repeatedly interferes with Gboard's capitalization.
        if (alreadyRemapped && allViewsHaveTargetDefinitions(rows)) {
            Log.d(TAG, "Mapping already active; skipping full key-definition reassignment.");
            return true;
        }

        if (!originalQwerty && !alreadyRemapped) {
            Log.d(TAG, "Waiting for complete QWERTY/remapped 10/9/7 rows.");
            return false;
        }

        Map<Character, View> viewByLetter = new LinkedHashMap<>();
        for (Row row : rows) {
            for (View key : row.keys) {
                char letter = readVisibleLetter(key);
                if (letter == 0 || viewByLetter.put(letter, key) != null) return false;
            }
        }

        if (viewByLetter.size() != 26) return false;
        for (char letter = 'a'; letter <= 'z'; letter++) {
            if (!viewByLetter.containsKey(letter)) return false;
        }

        Field definitionField = findDefinitionField(rows.get(0).keys.get(0));
        if (definitionField == null) {
            Log.e(TAG, "SoftKeyDef field was not found on SoftKeyView.");
            return false;
        }

        Class<?> definitionClass = definitionField.getType();
        Method setDefinition = findNativeSetDefinitionMethod(
                rows.get(0).keys.get(0), definitionClass);
        if (setDefinition == null) {
            Log.e(TAG, "Native SoftKeyView.setSoftKeyDef method was not found.");
            return false;
        }

        // Capture definitions by their own visible glyph. This works both before
        // the first remap (QWERTY is shown) and after the IME recreates its views
        // with this patch already active (the remapped alphabet is shown).
        if (ORIGINAL_DEFINITIONS.isEmpty()) {
            Map<Character, Object> captured = new HashMap<>();
            for (Map.Entry<Character, View> entry : viewByLetter.entrySet()) {
                Object definition = definitionField.get(entry.getValue());
                if (definition == null || !definitionClass.isInstance(definition)) {
                    Log.e(TAG, "A native key has no valid SoftKeyDef: " + entry.getKey());
                    return false;
                }
                captured.put(entry.getKey(), definition);
            }
            if (captured.size() != 26) return false;
            ORIGINAL_DEFINITIONS.putAll(captured);
        }

        if (ORIGINAL_DEFINITIONS.size() != 26) {
            Log.e(TAG, "The native key-definition cache is incomplete.");
            return false;
        }

        // Rebuild the per-view binding on every keyboard layout. This is
        // essential because Gboard may destroy/recreate SoftKeyView instances.
        ArrayList<View> changed = new ArrayList<>();
        LinkedHashMap<View, Object> previousDefinitions = new LinkedHashMap<>();

        for (int rowIndex = 0; rowIndex < rows.size(); rowIndex++) {
            Row row = rows.get(rowIndex);
            String wanted = TARGET_LABEL_ROWS[rowIndex];

            if (row.keys.size() != wanted.length()) return false;

            for (int column = 0; column < wanted.length(); column++) {
                View physicalSlot = row.keys.get(column);
                Object wantedDefinition = ORIGINAL_DEFINITIONS.get(wanted.charAt(column));
                Object currentDefinition = definitionField.get(physicalSlot);

                if (wantedDefinition == null || currentDefinition == null) return false;

                TARGET_DEFINITIONS_BY_VIEW.put(physicalSlot, wantedDefinition);
                previousDefinitions.put(physicalSlot, currentDefinition);
            }
        }

        // The setter hook below also enforces TARGET_DEFINITIONS_BY_VIEW.
        // Calling the native setter here keeps Gboard's own rendering/state logic.
        try {
            for (Map.Entry<View, Object> entry : previousDefinitions.entrySet()) {
                View key = entry.getKey();
                Object wantedDefinition = TARGET_DEFINITIONS_BY_VIEW.get(key);
                if (entry.getValue() == wantedDefinition) continue;

                setDefinition.invoke(key, wantedDefinition);
                changed.add(key);
            }
        } catch (Throwable failure) {
            Log.e(TAG, "Native key definition update failed; restoring previous models.", failure);
            for (int i = changed.size() - 1; i >= 0; i--) {
                View key = changed.get(i);
                try {
                    TARGET_DEFINITIONS_BY_VIEW.put(key, previousDefinitions.get(key));
                    setDefinition.invoke(key, previousDefinitions.get(key));
                } catch (Throwable rollbackFailure) {
                    Log.e(TAG, "A key model could not be rolled back.", rollbackFailure);
                }
            }
            return false;
        }

        Log.i(TAG, "Persistent native mapping active for physical QWERTY slots: "
                + "qfpzwglduh / asryjneio / tcxvbkm.");
        return true;
    }

    /**
     * Called at the start of the native SoftKeyView definition setter.
     * Gboard sometimes reassigns an original QWERTY definition after a key tap.
     * Returning the per-view target prevents that native rebind from undoing
     * the visual and action remap.
     */
    public static Object remapDefinition(View key, Object requestedDefinition) {
        try {
            if (key == null) return requestedDefinition;

            // Symbol/number pages can reuse SoftKeyView instances. Only enforce
            // the letter remap while this view is currently displaying a letter.
            if (readVisibleLetter(key) == 0) return requestedDefinition;

            Object wanted = TARGET_DEFINITIONS_BY_VIEW.get(key);
            return wanted != null ? wanted : requestedDefinition;
        } catch (Throwable error) {
            Log.w(TAG, "Could not enforce the persistent key definition.", error);
            return requestedDefinition;
        }
    }

    private static boolean isAlreadyRemapped(ViewGroup root) {
        ArrayList<View> keyViews = new ArrayList<>();
        collectSoftKeys(root, keyViews);

        ArrayList<Row> rows = buildRows(root, keyViews);
        if (rows == null || rows.size() != TARGET_LABEL_ROWS.length) return false;

        for (int rowIndex = 0; rowIndex < rows.size(); rowIndex++) {
            if (!TARGET_LABEL_ROWS[rowIndex].equals(rowLetters(rows.get(rowIndex)))) {
                return false;
            }
        }
        return allViewsHaveTargetDefinitions(rows);
    }

    private static boolean allViewsHaveTargetDefinitions(List<Row> rows) {
        int count = 0;
        for (Row row : rows) {
            for (View key : row.keys) {
                if (!TARGET_DEFINITIONS_BY_VIEW.containsKey(key)) return false;
                count++;
            }
        }
        return count == 26;
    }

    private static ArrayList<Row> buildRows(View root, List<View> keys) {
        ArrayList<Row> rows = new ArrayList<>();
        ArrayList<Integer> centers = new ArrayList<>();
        int tolerance = dp(root, 18);

        for (View key : keys) {
            char letter = readVisibleLetter(key);
            if (letter == 0 || key.getWidth() <= 0 || key.getHeight() <= 0) continue;

            int y = centerY(key);
            int index = closestRow(centers, y, tolerance);
            if (index >= 0) {
                Row row = rows.get(index);
                row.keys.add(key);
                int count = row.keys.size();
                centers.set(index, ((count - 1) * centers.get(index) + y) / count);
            } else {
                int insertAt = 0;
                while (insertAt < centers.size() && centers.get(insertAt) < y) {
                    insertAt++;
                }
                Row row = new Row();
                row.keys.add(key);
                rows.add(insertAt, row);
                centers.add(insertAt, y);
            }
        }

        if (rows.size() != 3) return null;

        for (Row row : rows) {
            Collections.sort(row.keys,
                    Comparator.comparingInt(UniformLayoutRuntime::centerX));
        }

        if (rows.get(0).keys.size() != 10
                || rows.get(1).keys.size() != 9
                || rows.get(2).keys.size() != 7) {
            return null;
        }
        return rows;
    }

    private static boolean matchesRows(String[] actual, String[] expected) {
        if (actual.length != expected.length) return false;
        for (int i = 0; i < actual.length; i++) {
            if (!expected[i].equals(actual[i])) return false;
        }
        return true;
    }

    private static String rowLetters(Row row) {
        StringBuilder result = new StringBuilder(row.keys.size());
        for (View key : row.keys) {
            char letter = readVisibleLetter(key);
            if (letter == 0) return "";
            result.append(letter);
        }
        return result.toString();
    }

    private static void collectSoftKeys(View view, List<View> result) {
        if (view == null) return;

        if (isSoftKeyView(view)) {
            if (view.getVisibility() == View.VISIBLE) result.add(view);
            return;
        }

        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                collectSoftKeys(group.getChildAt(i), result);
            }
        }
    }

    private static boolean isSoftKeyView(View view) {
        for (Class<?> type = view.getClass(); type != null; type = type.getSuperclass()) {
            if (SOFT_KEY_CLASS.equals(type.getName())) return true;
        }
        return false;
    }

    private static char readVisibleLetter(View key) {
        String visible = findLetterText(key);
        if (visible == null || visible.length() != 1) return 0;
        char letter = Character.toLowerCase(visible.charAt(0));
        return letter >= 'a' && letter <= 'z' ? letter : 0;
    }

    private static String findLetterText(View view) {
        try {
            if (view instanceof TextView) {
                CharSequence text = ((TextView) view).getText();
                if (text != null) {
                    String value = text.toString().trim();
                    if (value.length() == 1) {
                        char c = Character.toLowerCase(value.charAt(0));
                        if (c >= 'a' && c <= 'z') return value;
                    }
                }
            }

            if (view instanceof ViewGroup) {
                ViewGroup group = (ViewGroup) view;
                for (int i = 0; i < group.getChildCount(); i++) {
                    String value = findLetterText(group.getChildAt(i));
                    if (value != null) return value;
                }
            }

            CharSequence description = view.getContentDescription();
            if (description != null) {
                String value = description.toString().trim();
                if (value.length() == 1) {
                    char c = Character.toLowerCase(value.charAt(0));
                    if (c >= 'a' && c <= 'z') return value;
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static Field findDefinitionField(View key) {
        for (Class<?> type = key.getClass(); type != null; type = type.getSuperclass()) {
            for (Field field : type.getDeclaredFields()) {
                if (!SOFT_KEY_DEF_CLASS.equals(field.getType().getName())) continue;
                try {
                    field.setAccessible(true);
                    return field;
                } catch (Throwable ignored) {}
            }
        }
        return null;
    }

    private static Method findNativeSetDefinitionMethod(View key, Class<?> definitionClass) {
        for (Class<?> type = key.getClass(); type != null; type = type.getSuperclass()) {
            try {
                Method method = type.getDeclaredMethod("c", definitionClass);
                method.setAccessible(true);
                return method;
            } catch (NoSuchMethodException ignored) {
                // Continue through the class hierarchy.
            } catch (Throwable error) {
                Log.w(TAG, "Could not access the native key-definition setter.", error);
                return null;
            }
        }
        return null;
    }

    private static int closestRow(List<Integer> centers, int y, int tolerance) {
        int bestIndex = -1;
        int bestDistance = Integer.MAX_VALUE;
        for (int i = 0; i < centers.size(); i++) {
            int distance = Math.abs(centers.get(i) - y);
            if (distance <= tolerance && distance < bestDistance) {
                bestIndex = i;
                bestDistance = distance;
            }
        }
        return bestIndex;
    }

    private static int centerX(View view) {
        int[] xy = new int[2];
        view.getLocationOnScreen(xy);
        return xy[0] + view.getWidth() / 2;
    }

    private static int centerY(View view) {
        int[] xy = new int[2];
        view.getLocationOnScreen(xy);
        return xy[1] + view.getHeight() / 2;
    }

    private static int dp(View view, float value) {
        return Math.round(value * view.getResources().getDisplayMetrics().density);
    }

    private static final class Row {
        final ArrayList<View> keys = new ArrayList<>();
    }
}
