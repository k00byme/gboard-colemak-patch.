package app.keyboard.layout.runtime;

import android.util.Log;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Changes only SoftKeyDef's display-label list.
 *
 * The original PRESS, LONG_PRESS, SLIDE_UP, and SLIDE_DOWN action definitions
 * are carried across unchanged. Therefore the key's physical QWERTY position
 * and the character it commits remain the same.
 */
public final class GboardVisualKeyRuntime {
    private static final String TAG = "GboardVisualLayout";

    private static final String[] QWERTY_ROWS = {
            "qwertyuiop",
            "asdfghjkl",
            "zxcvbnm"
    };

    private static final String[] DISPLAY_ROWS = {
            "qfpzwglduh",
            "asryjneio",
            "tcxvbkm"
    };

    private static final Map<ClassLoader, ReflectionHandles> HANDLES =
            new WeakHashMap<>();

    private GboardVisualKeyRuntime() {}

    /**
     * Called before Gboard binds a SoftKeyDef to a SoftKeyView.
     * Returns the original metadata when the key is not a supported Latin
     * letter or whenever reflection fails.
     */
    public static Object remapIncomingMetadata(Object metadata) {
        if (metadata == null) return null;

        try {
            ReflectionHandles handles = reflectionHandles(
                    metadata.getClass().getClassLoader());

            List<?> labels = asList(handles.keyLabelTextsField.get(metadata));
            if (labels == null || labels.isEmpty()) return metadata;

            int primaryIndex = firstNonBlankLabelIndex(labels);
            if (primaryIndex < 0) return metadata;

            String visibleLabel = String.valueOf(labels.get(primaryIndex));
            if (visibleLabel.length() != 1 || !isAsciiLetter(visibleLabel.charAt(0))) {
                return metadata;
            }

            String originalPressText = firstPressText(metadata, handles);
            if (originalPressText == null || originalPressText.length() != 1
                    || !isAsciiLetter(originalPressText.charAt(0))) {
                return metadata;
            }

            char source = Character.toLowerCase(originalPressText.charAt(0));
            char target = mapQwertyLetter(source);
            if (target == 0) return metadata;

            char visible = Character.toLowerCase(visibleLabel.charAt(0));
            // Accept either the original label or the already-remapped label.
            // This makes repeated Gboard bind calls idempotent.
            if (visible == target) return metadata;
            if (visible != source) return metadata;

            if (Character.isUpperCase(visibleLabel.charAt(0))) {
                target = Character.toUpperCase(target);
            }

            ArrayList<Object> copiedLabels = new ArrayList<>(labels);
            copiedLabels.set(primaryIndex, String.valueOf(target));

            Object immutableLabels = handles.immutableListCopyMethod.invoke(
                    null, copiedLabels);

            // Construct a fresh SoftKeyDef with only field "i" (the visible
            // label texts) replaced. Field "h" (all action definitions) and
            // every other metadata field are passed through unchanged.
            Object patched = handles.metadataConstructor.newInstance(
                    handles.composeField.get(metadata),
                    Integer.valueOf(handles.firstIntField.getInt(metadata)),
                    Integer.valueOf(handles.secondIntField.getInt(metadata)),
                    handles.actionDefinitionsField.get(metadata),
                    immutableLabels,
                    handles.labelIdsField.get(metadata),
                    handles.secondaryLabelsField.get(metadata),
                    handles.secondaryLabelIdsField.get(metadata),
                    handles.firstStringField.get(metadata),
                    handles.secondStringField.get(metadata));

            return patched != null ? patched : metadata;
        } catch (Throwable error) {
            Log.w(TAG, "Could not remap a SoftKeyDef display label; keeping native key.", error);
            return metadata;
        }
    }

    private static String firstPressText(
            Object metadata, ReflectionHandles handles) throws Exception {
        Object pressAction = handles.pressActionLookupMethod.invoke(
                metadata, handles.pressActionType);
        if (pressAction == null) return null;

        List<?> entries = asList(handles.actionEntriesField.get(pressAction));
        if (entries == null) return null;

        for (Object entry : entries) {
            if (entry == null) continue;
            Object payload = handles.actionEntryPayloadField.get(entry);
            if (!(payload instanceof CharSequence)) continue;

            String text = payload.toString();
            if (!text.trim().isEmpty()) return text;
        }

        return null;
    }

    private static int firstNonBlankLabelIndex(List<?> labels) {
        for (int i = 0; i < labels.size(); i++) {
            Object value = labels.get(i);
            if (value != null && !value.toString().trim().isEmpty()) return i;
        }
        return -1;
    }

    private static char mapQwertyLetter(char source) {
        for (int row = 0; row < QWERTY_ROWS.length; row++) {
            int index = QWERTY_ROWS[row].indexOf(source);
            if (index >= 0) return DISPLAY_ROWS[row].charAt(index);
        }
        return 0;
    }

    private static boolean isAsciiLetter(char value) {
        return (value >= 'a' && value <= 'z') || (value >= 'A' && value <= 'Z');
    }

    @SuppressWarnings("unchecked")
    private static List<?> asList(Object value) {
        return value instanceof List<?> ? (List<?>) value : null;
    }

    private static ReflectionHandles reflectionHandles(ClassLoader classLoader)
            throws Exception {
        synchronized (HANDLES) {
            ReflectionHandles cached = HANDLES.get(classLoader);
            if (cached != null) return cached;

            ReflectionHandles created = new ReflectionHandles(classLoader);
            HANDLES.put(classLoader, created);
            return created;
        }
    }

    private static final class ReflectionHandles {
        final Field composeField;
        final Field firstIntField;
        final Field secondIntField;
        final Field actionDefinitionsField;
        final Field keyLabelTextsField;
        final Field labelIdsField;
        final Field secondaryLabelsField;
        final Field secondaryLabelIdsField;
        final Field firstStringField;
        final Field secondStringField;

        final Method immutableListCopyMethod;
        final Constructor<?> metadataConstructor;

        final Method pressActionLookupMethod;
        final Field actionEntriesField;
        final Field actionEntryPayloadField;
        final Object pressActionType;

        ReflectionHandles(ClassLoader classLoader) throws Exception {
            Class<?> metadataClass = Class.forName(
                    "com.google.android.libraries.inputmethod.metadata.SoftKeyDef",
                    false, classLoader);
            Class<?> actionTypeClass = Class.forName("qae", false, classLoader);
            Class<?> actionDefClass = Class.forName(
                    "com.google.android.libraries.inputmethod.metadata.ActionDef",
                    false, classLoader);
            Class<?> actionEntryClass = Class.forName("qbc", false, classLoader);

            composeField = field(metadataClass, "e");
            firstIntField = field(metadataClass, "f");
            secondIntField = field(metadataClass, "g");
            actionDefinitionsField = field(metadataClass, "h");
            keyLabelTextsField = field(metadataClass, "i");
            labelIdsField = field(metadataClass, "j");
            secondaryLabelsField = field(metadataClass, "k");
            secondaryLabelIdsField = field(metadataClass, "l");
            firstStringField = field(metadataClass, "m");
            secondStringField = field(metadataClass, "n");

            Class<?> listClass = keyLabelTextsField.getType();
            immutableListCopyMethod = listClass.getDeclaredMethod(
                    "o", Collection.class);
            immutableListCopyMethod.setAccessible(true);

            metadataConstructor = metadataClass.getDeclaredConstructor(
                    composeField.getType(),
                    int.class,
                    int.class,
                    actionDefinitionsField.getType(),
                    keyLabelTextsField.getType(),
                    int[].class,
                    secondaryLabelsField.getType(),
                    int[].class,
                    String.class,
                    String.class);
            metadataConstructor.setAccessible(true);

            pressActionLookupMethod = metadataClass.getDeclaredMethod(
                    "g", actionTypeClass);
            actionEntriesField = field(actionDefClass, "f");
            actionEntryPayloadField = field(actionEntryClass, "e");

            @SuppressWarnings({"rawtypes", "unchecked"})
            Object press = Enum.valueOf(
                    (Class<? extends Enum>) actionTypeClass.asSubclass(Enum.class),
                    "PRESS");
            pressActionType = press;

            pressActionLookupMethod.setAccessible(true);
        }

        private static Field field(Class<?> owner, String name)
                throws NoSuchFieldException {
            Field field = owner.getDeclaredField(name);
            field.setAccessible(true);
            return field;
        }
    }
}
