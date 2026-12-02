package app.keyboard.layout.runtime;

import android.text.TextUtils;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Minimal runtime for the uniform Gboard layout patch.
 *
 * Existing native SoftKeyView instances are moved between their original slots.
 * Each horizontal key row is then measured with equal weight and standardized
 * horizontal margins. No input handlers, themes, colors, or key actions change.
 */
public final class UniformLayoutRuntime {
    private static final String TAG = "GboardUniformLayout";
    private static final String KEY_CLASS =
            "com.google.android.libraries.inputmethod.widgets.SoftKeyView";
    private static final String[] TARGET_ROWS = {
            "qfpzwglduh",
            "asryjneio",
            "tcxvbkm"
    };

    private static final WeakHashMap<View, Boolean> PENDING = new WeakHashMap<>();
    private static final WeakHashMap<View, Boolean> APPLIED = new WeakHashMap<>();

    private UniformLayoutRuntime() {}

    /** Called after Gboard's native SoftKeyboardView.onLayout method returns. */
    public static void afterLayout(View keyboard) {
        try {
            if (!(keyboard instanceof ViewGroup)) return;
            final ViewGroup root = (ViewGroup) keyboard;

            if (Boolean.TRUE.equals(APPLIED.get(root))
                    || Boolean.TRUE.equals(PENDING.get(root))) return;

            PENDING.put(root, Boolean.TRUE);
            boolean queued = root.post(() -> {
                PENDING.remove(root);
                if (Boolean.TRUE.equals(APPLIED.get(root))) return;

                try {
                    List<Row> rows = applyUniformLayout(root);
                    if (rows == null) {
                        Log.d(TAG, "Waiting for the complete 10/9/7 Latin keyboard.");
                        return;
                    }

                    APPLIED.put(root, Boolean.TRUE);
                    verifyAfterNextLayout(root, rows);
                } catch (Throwable error) {
                    Log.e(TAG, "Could not apply the uniform keyboard layout.", error);
                }
            });

            if (!queued) PENDING.remove(root);
        } catch (Throwable error) {
            Log.e(TAG, "Layout callback failed safely.", error);
        }
    }

    private static List<Row> applyUniformLayout(ViewGroup root) {
        ArrayList<View> keyViews = new ArrayList<>();
        collectKeys(root, keyViews);

        Map<Character, View> byLetter = new HashMap<>();
        ArrayList<Row> rows = new ArrayList<>();
        ArrayList<Integer> rowCenters = new ArrayList<>();
        int minimumHeight = Integer.MAX_VALUE;

        for (View key : keyViews) {
            String label = visibleLabel(key);
            if (!isLatinLetter(label)) continue;

            char letter = Character.toLowerCase(label.charAt(0));
            if (byLetter.put(letter, key) != null) return null;

            minimumHeight = Math.min(minimumHeight, key.getHeight());
            int[] xy = new int[2];
            key.getLocationOnScreen(xy);
            int centerY = xy[1] + key.getHeight() / 2;

            int rowIndex = closestRow(rowCenters, centerY, dp(root, 16));
            if (rowIndex >= 0) {
                Row row = rows.get(rowIndex);
                row.slots.add(key);
                int count = row.slots.size();
                rowCenters.set(rowIndex,
                        ((count - 1) * rowCenters.get(rowIndex) + centerY) / count);
            } else {
                int insertAt = 0;
                while (insertAt < rowCenters.size()
                        && rowCenters.get(insertAt) < centerY) {
                    insertAt++;
                }
                Row row = new Row();
                row.slots.add(key);
                rows.add(insertAt, row);
                rowCenters.add(insertAt, centerY);
            }
        }

        if (byLetter.size() != 26 || rows.size() != 3
                || minimumHeight == Integer.MAX_VALUE) return null;

        for (char letter = 'a'; letter <= 'z'; letter++) {
            if (!byLetter.containsKey(letter)) return null;
        }

        int tolerance = Math.max(dp(root, 10), minimumHeight / 3);
        for (int rowIndex = 0; rowIndex < rows.size(); rowIndex++) {
            Row row = rows.get(rowIndex);
            Collections.sort(row.slots, Comparator.comparingInt(UniformLayoutRuntime::centerX));

            if (row.slots.size() != TARGET_ROWS[rowIndex].length()) return null;

            View first = row.slots.get(0);
            if (!(first.getParent() instanceof LinearLayout)) return null;

            row.parent = (LinearLayout) first.getParent();
            if (row.parent.getOrientation() != LinearLayout.HORIZONTAL) return null;

            for (View slot : row.slots) {
                if (slot.getParent() != row.parent
                        || Math.abs(centerY(slot) - centerY(first)) > tolerance) {
                    return null;
                }
            }

            for (int previous = 0; previous < rowIndex; previous++) {
                if (rows.get(previous).parent == row.parent) return null;
            }

            row.leftMargin = medianMargin(row.slots, true);
            row.rightMargin = medianMargin(row.slots, false);
        }

        // Map each physical slot to the existing native key object required there.
        Map<View, View> replacements = new HashMap<>();
        for (int rowIndex = 0; rowIndex < rows.size(); rowIndex++) {
            Row row = rows.get(rowIndex);
            String wanted = TARGET_ROWS[rowIndex];
            for (int column = 0; column < wanted.length(); column++) {
                View nativeKey = byLetter.get(wanted.charAt(column));
                if (nativeKey == null) return null;
                replacements.put(row.slots.get(column), nativeKey);
                row.finalKeys.add(nativeKey);
            }
        }

        // Snapshot all row children and their original slot parameters before detaching.
        LinkedHashMap<LinearLayout, ArrayList<ChildSlot>> snapshots = new LinkedHashMap<>();
        for (Row row : rows) {
            LinearLayout parent = row.parent;
            if (snapshots.containsKey(parent)) return null;

            ArrayList<ChildSlot> children = new ArrayList<>();
            for (int i = 0; i < parent.getChildCount(); i++) {
                View child = parent.getChildAt(i);
                ViewGroup.LayoutParams params = child.getLayoutParams();
                if (params == null) return null;
                children.add(new ChildSlot(child, copyParams(params)));
            }
            snapshots.put(parent, children);
        }

        // Detach every row first so native key views can safely cross between rows.
        for (LinearLayout parent : snapshots.keySet()) {
            parent.removeAllViews();
            parent.setWeightSum(0f);
        }

        // Rebuild the three rows, keeping all non-letter children in their original slots.
        for (Row row : rows) {
            ArrayList<ChildSlot> children = snapshots.get(row.parent);
            Set<View> finalLetterKeys = new HashSet<>(row.finalKeys);

            for (ChildSlot slot : children) {
                View child = replacements.containsKey(slot.view)
                        ? replacements.get(slot.view) : slot.view;
                ViewGroup.LayoutParams params = copyParams(slot.params);

                if (finalLetterKeys.contains(child)) {
                    LinearLayout.LayoutParams letterParams =
                            asLinearParams(params, child);
                    letterParams.width = 0;
                    letterParams.weight = 1f;
                    letterParams.leftMargin = row.leftMargin;
                    letterParams.rightMargin = row.rightMargin;
                    child.setMinimumWidth(0);
                    row.parent.addView(child, letterParams);
                } else {
                    row.parent.addView(child, params);
                }
            }

            // Zero means LinearLayout calculates the sum from its current children.
            row.parent.setWeightSum(0f);
            row.parent.requestLayout();
            row.parent.invalidate();
        }

        Log.i(TAG, "Reordered 26 native keys into qfpzwglduh / asryjneio / tcxvbkm.");
        return rows;
    }

    private static void verifyAfterNextLayout(ViewGroup root, List<Row> rows) {
        if (root.getViewTreeObserver() == null
                || !root.getViewTreeObserver().isAlive()) return;

        final ViewTreeObserver observer = root.getViewTreeObserver();
        final ViewTreeObserver.OnGlobalLayoutListener listener =
                new ViewTreeObserver.OnGlobalLayoutListener() {
                    private boolean fixedAttempted;

                    @Override
                    public void onGlobalLayout() {
                        try {
                            if (!observer.isAlive()) return;
                            observer.removeOnGlobalLayoutListener(this);

                            boolean uniform = allRowsUniform(rows);
                            if (!uniform && !fixedAttempted) {
                                fixedAttempted = true;
                                boolean changed = true;
                                for (Row row : rows) {
                                    changed &= applyFixedEqualWidth(row);
                                }
                                if (changed) {
                                    for (Row row : rows) {
                                        row.parent.requestLayout();
                                        row.parent.invalidate();
                                    }
                                    verifyFixedWidthsOnNextLayout(root, rows);
                                } else {
                                    Log.w(TAG, "Could not calculate fixed equal widths for every row.");
                                }
                            } else if (!uniform) {
                                Log.w(TAG, "Measured key widths are not uniform after normalization.");
                            } else {
                                Log.i(TAG, "Verified equal measured widths in all three letter rows.");
                            }
                        } catch (Throwable error) {
                            Log.e(TAG, "Post-layout width verification failed.", error);
                        }
                    }
                };

        observer.addOnGlobalLayoutListener(listener);
        root.requestLayout();
    }

    private static void verifyFixedWidthsOnNextLayout(ViewGroup root, List<Row> rows) {
        if (!root.getViewTreeObserver().isAlive()) return;
        final ViewTreeObserver observer = root.getViewTreeObserver();
        observer.addOnGlobalLayoutListener(new ViewTreeObserver.OnGlobalLayoutListener() {
            @Override
            public void onGlobalLayout() {
                if (!observer.isAlive()) return;
                observer.removeOnGlobalLayoutListener(this);
                if (allRowsUniform(rows)) {
                    Log.i(TAG, "Verified equal widths using fixed row dimensions.");
                } else {
                    Log.e(TAG, "Equal-width verification failed after fixed-size fallback.");
                }
            }
        });
        root.requestLayout();
    }

    private static boolean allRowsUniform(List<Row> rows) {
        for (Row row : rows) {
            int min = Integer.MAX_VALUE;
            int max = Integer.MIN_VALUE;
            for (View key : row.finalKeys) {
                int width = key.getWidth();
                min = Math.min(min, width);
                max = Math.max(max, width);
            }
            if (min <= 0 || max - min > 1) return false;
        }
        return true;
    }

    /**
     * Fallback for rows where weighted measurement did not yield equal pixels.
     * The width is calculated from the measured row width after accounting for
     * parent padding, non-letter children, and every child's horizontal margins.
     */
    private static boolean applyFixedEqualWidth(Row row) {
        try {
            LinearLayout parent = row.parent;
            int available = parent.getWidth() - parent.getPaddingLeft()
                    - parent.getPaddingRight();
            int horizontalMargins = 0;
            int fixedChildren = 0;
            Set<View> letters = new HashSet<>(row.finalKeys);

            for (int i = 0; i < parent.getChildCount(); i++) {
                View child = parent.getChildAt(i);
                ViewGroup.LayoutParams raw = child.getLayoutParams();
                int left = raw instanceof ViewGroup.MarginLayoutParams
                        ? ((ViewGroup.MarginLayoutParams) raw).leftMargin : 0;
                int right = raw instanceof ViewGroup.MarginLayoutParams
                        ? ((ViewGroup.MarginLayoutParams) raw).rightMargin : 0;
                horizontalMargins += left + right;
                if (!letters.contains(child)) {
                    fixedChildren += child.getWidth();
                }
            }

            int equalWidth = (available - horizontalMargins - fixedChildren)
                    / row.finalKeys.size();
            if (equalWidth <= 0) return false;

            for (View key : row.finalKeys) {
                ViewGroup.LayoutParams raw = key.getLayoutParams();
                if (!(raw instanceof LinearLayout.LayoutParams)) return false;
                LinearLayout.LayoutParams params =
                        new LinearLayout.LayoutParams((LinearLayout.LayoutParams) raw);
                params.width = equalWidth;
                params.weight = 0f;
                key.setLayoutParams(params);
            }
            parent.setWeightSum(0f);
            return true;
        } catch (Throwable error) {
            Log.w(TAG, "Fixed-width fallback was unavailable.", error);
            return false;
        }
    }

    private static int medianMargin(List<View> slots, boolean left) {
        ArrayList<Integer> values = new ArrayList<>();
        for (View view : slots) {
            ViewGroup.LayoutParams params = view.getLayoutParams();
            int value = 0;
            if (params instanceof ViewGroup.MarginLayoutParams) {
                ViewGroup.MarginLayoutParams margins = (ViewGroup.MarginLayoutParams) params;
                value = left ? margins.leftMargin : margins.rightMargin;
            }
            values.add(value);
        }
        Collections.sort(values);
        return values.get(values.size() / 2);
    }

    private static int closestRow(List<Integer> centers, int y, int tolerance) {
        int best = -1;
        int distance = Integer.MAX_VALUE;
        for (int i = 0; i < centers.size(); i++) {
            int current = Math.abs(centers.get(i) - y);
            if (current <= tolerance && current < distance) {
                best = i;
                distance = current;
            }
        }
        return best;
    }

    private static void collectKeys(View view, List<View> result) {
        if (view == null) return;
        if (isSoftKey(view)) {
            if (view.getVisibility() == View.VISIBLE) result.add(view);
            return;
        }
        if (!(view instanceof ViewGroup)) return;

        ViewGroup group = (ViewGroup) view;
        for (int i = 0; i < group.getChildCount(); i++) {
            collectKeys(group.getChildAt(i), result);
        }
    }

    private static boolean isSoftKey(View view) {
        for (Class<?> type = view.getClass(); type != null; type = type.getSuperclass()) {
            if (KEY_CLASS.equals(type.getName())) return true;
        }
        return false;
    }

    private static boolean isLatinLetter(String value) {
        if (TextUtils.isEmpty(value) || value.trim().length() != 1) return false;
        char c = Character.toLowerCase(value.trim().charAt(0));
        return c >= 'a' && c <= 'z';
    }

    private static String visibleLabel(View view) {
        String childText = findText(view);
        if (!TextUtils.isEmpty(childText)) return childText.trim();

        try {
            CharSequence description = view.getContentDescription();
            if (!TextUtils.isEmpty(description)) return description.toString().trim();
            Object tag = view.getTag();
            if (tag instanceof CharSequence && !TextUtils.isEmpty((CharSequence) tag)) {
                return tag.toString().trim();
            }
        } catch (Throwable ignored) {}
        return "";
    }

    private static String findText(View view) {
        try {
            if (view instanceof TextView) {
                CharSequence text = ((TextView) view).getText();
                if (!TextUtils.isEmpty(text)) return text.toString();
            }
            if (view instanceof ViewGroup) {
                ViewGroup group = (ViewGroup) view;
                for (int i = 0; i < group.getChildCount(); i++) {
                    String text = findText(group.getChildAt(i));
                    if (!TextUtils.isEmpty(text)) return text;
                }
            }
        } catch (Throwable ignored) {}
        return null;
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

    private static ViewGroup.LayoutParams copyParams(ViewGroup.LayoutParams params) {
        if (params instanceof LinearLayout.LayoutParams) {
            return new LinearLayout.LayoutParams((LinearLayout.LayoutParams) params);
        }
        if (params instanceof ViewGroup.MarginLayoutParams) {
            return new ViewGroup.MarginLayoutParams((ViewGroup.MarginLayoutParams) params);
        }
        return new ViewGroup.LayoutParams(params);
    }

    private static LinearLayout.LayoutParams asLinearParams(
            ViewGroup.LayoutParams params, View child) {
        if (params instanceof LinearLayout.LayoutParams) {
            return new LinearLayout.LayoutParams((LinearLayout.LayoutParams) params);
        }
        if (params instanceof ViewGroup.MarginLayoutParams) {
            return new LinearLayout.LayoutParams(
                    (ViewGroup.MarginLayoutParams) params);
        }
        return new LinearLayout.LayoutParams(params.width, params.height, 1f);
    }

    private static final class Row {
        final ArrayList<View> slots = new ArrayList<>();
        final ArrayList<View> finalKeys = new ArrayList<>();
        LinearLayout parent;
        int leftMargin;
        int rightMargin;
    }

    private static final class ChildSlot {
        final View view;
        final ViewGroup.LayoutParams params;

        ChildSlot(View view, ViewGroup.LayoutParams params) {
            this.view = view;
            this.params = params;
        }
    }
}
