package app.gst.morphe.runtime;

import android.graphics.Color;
import android.graphics.Rect;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.TextView;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/** Runtime for the Game Screen Translate adaptive, movable result card. */
public final class GSTPopupRuntime {
    private static final int FALLBACK_CARD = Color.rgb(51, 51, 51);
    private static final int DARK_TEXT = Color.rgb(24, 24, 24);
    private static final int WHITE_TEXT = Color.WHITE;

    private GSTPopupRuntime() {}

    /** Keep runtime failures isolated from the host translation flow. */
    public static void apply(Object floatResult, Object textBlock) {
        try {
            Object binding = readField(floatResult, "binding");
            if (binding == null) return;

            Object cardValue = readField(binding, "cardPopup");
            if (!(cardValue instanceof View)) return;
            final View card = (View) cardValue;

            Object rawColor = invoke(textBlock, "getBackgroundColor");
            if (rawColor instanceof Number) {
                int color = normalizeColor(((Number) rawColor).intValue());
                setCardColor(card, color);
                int foreground = contrastingTextColor(color);

                Object origin = readField(binding, "origin");
                Object translation = readField(binding, "translation");
                if (origin instanceof TextView) ((TextView) origin).setTextColor(foreground);
                if (translation instanceof TextView) ((TextView) translation).setTextColor(foreground);
            }

            Object rawRect = invoke(textBlock, "getRect");
            if (!(rawRect instanceof Rect)) return;
            final Rect selected = new Rect((Rect) rawRect);

            // cardPopup is MATCH_PARENT width. Keep its native horizontal margins;
            // only its Y position should be derived from the detected text block.
            card.post(new Runnable() {
                @Override public void run() {
                    try {
                        ViewParent rawParent = card.getParent();
                        if (!(rawParent instanceof ViewGroup)) return;
                        ViewGroup parent = (ViewGroup) rawParent;

                        // OCR rectangles are in screenshot/screen coordinates.
                        // Convert to the popup container's local coordinate space.
                        int[] parentLocation = new int[2];
                        parent.getLocationOnScreen(parentLocation);
                        Rect localSelected = new Rect(selected);
                        localSelected.offset(-parentLocation[0], -parentLocation[1]);

                        placeOutsideSelection(card, parent, localSelected);
                        installDrag(card, parent, localSelected);
                    } catch (Throwable ignored) {
                        // A delayed overlay callback must not crash the host app.
                    }
                }
            });
        } catch (Throwable ignored) {
            // A visual patch must never terminate the translation flow.
        }
    }

    private static int normalizeColor(int color) {
        int alpha = Color.alpha(color);
        if (alpha == 255) return color;
        if (alpha == 0) return FALLBACK_CARD;
        return Color.rgb(
                composite(Color.red(color), alpha, Color.red(FALLBACK_CARD)),
                composite(Color.green(color), alpha, Color.green(FALLBACK_CARD)),
                composite(Color.blue(color), alpha, Color.blue(FALLBACK_CARD))
        );
    }

    private static void setCardColor(View card, int color) {
        try {
            // CardView's own API preserves its rounded background drawable.
            Method method = card.getClass().getMethod("setCardBackgroundColor", int.class);
            method.invoke(card, color);
        } catch (Throwable ignored) {
            card.setBackgroundColor(color);
        }
    }

    private static void placeOutsideSelection(View card, ViewGroup parent, Rect selected) {
        int parentHeight = parent.getHeight();
        int cardHeight = card.getHeight();
        if (cardHeight <= 0) cardHeight = card.getMeasuredHeight();
        if (parentHeight <= 0 || cardHeight <= 0) return;

        int gap = Math.max(8, Math.round(card.getResources().getDisplayMetrics().density * 8.0f));
        float above = selected.top - cardHeight - gap;
        float below = selected.bottom + gap;
        boolean aboveFits = above >= 0;
        boolean belowFits = below + cardHeight <= parentHeight;

        float y;
        if (aboveFits && belowFits) y = above;
        else if (aboveFits) y = above;
        else if (belowFits) y = below;
        else {
            int roomAbove = selected.top;
            int roomBelow = parentHeight - selected.bottom;
            y = roomAbove >= roomBelow ? above : below;
        }

        // setX/setY are absolute coordinates (left/top + translation), not
        // parent-relative coordinates. Using setX(card.getLeft()) doubled X.
        // Keep the layout's original horizontal position and translate only Y.
        card.setTranslationX(0.0f);
        float targetY = clamp(y, 0.0f, Math.max(0.0f, parentHeight - cardHeight));
        card.setTranslationY(targetY - card.getTop());
    }

    /** The card is vertically draggable, but cannot be dropped over the OCR box. */
    private static void installDrag(final View card, final ViewGroup parent, final Rect selected) {
        card.setClickable(true);
        card.setOnTouchListener(new View.OnTouchListener() {
            private float downRawY;
            private float startY;
            private boolean moved;
            private final float touchSlop = Math.max(8.0f,
                    card.getResources().getDisplayMetrics().density * 8.0f);
            private final int gap = Math.max(8, Math.round(card.getResources()
                    .getDisplayMetrics().density * 8.0f));

            @Override public boolean onTouch(View view, MotionEvent event) {
                try {
                int action = event.getActionMasked();
                if (action == MotionEvent.ACTION_DOWN) {
                    downRawY = event.getRawY();
                    startY = card.getY();
                    moved = false;
                    return true;
                }
                if (action == MotionEvent.ACTION_MOVE) {
                    float delta = event.getRawY() - downRawY;
                    if (!moved && Math.abs(delta) < touchSlop) return true;
                    moved = true;

                    float proposed = startY + delta;
                    int height = card.getHeight();
                    int maxY = Math.max(0, parent.getHeight() - height);
                    proposed = clamp(proposed, 0.0f, (float) maxY);

                    boolean overlaps = proposed < selected.bottom + gap
                            && proposed + height > selected.top - gap;
                    if (overlaps) {
                        float above = selected.top - height - gap;
                        float below = selected.bottom + gap;
                        boolean aboveFits = above >= 0;
                        boolean belowFits = below + height <= parent.getHeight();
                        if (aboveFits && belowFits) {
                            proposed = Math.abs(proposed - above) <= Math.abs(proposed - below)
                                    ? above : below;
                        } else if (aboveFits) proposed = above;
                        else if (belowFits) proposed = below;
                    }

                    // proposed is the desired top in parent coordinates.
                    card.setTranslationX(0.0f);
                    card.setTranslationY(clamp(proposed, 0.0f, (float) maxY)
                            - card.getTop());
                    return true;
                }
                if (action == MotionEvent.ACTION_UP) {
                    if (!moved) parent.performClick();
                    return true;
                }
                if (action == MotionEvent.ACTION_CANCEL) return true;
                return true;
                } catch (Throwable ignored) {
                    return false;
                }
            }
        });
    }

    private static int contrastingTextColor(int color) {
        double red = linearize(Color.red(color) / 255.0);
        double green = linearize(Color.green(color) / 255.0);
        double blue = linearize(Color.blue(color) / 255.0);
        double luminance = 0.2126 * red + 0.7152 * green + 0.0722 * blue;
        return luminance > 0.48 ? DARK_TEXT : WHITE_TEXT;
    }

    private static int composite(int foreground, int alpha, int background) {
        return (foreground * alpha + background * (255 - alpha)) / 255;
    }

    private static double linearize(double value) {
        return value <= 0.04045 ? value / 12.92
                : Math.pow((value + 0.055) / 1.055, 2.4);
    }

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(value, max));
    }

    private static Object invoke(Object target, String name) {
        if (target == null) return null;
        try {
            Method method = target.getClass().getMethod(name);
            method.setAccessible(true);
            return method.invoke(target);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object readField(Object target, String name) {
        if (target == null) return null;
        for (Class<?> type = target.getClass(); type != null; type = type.getSuperclass()) {
            try {
                Field field = type.getDeclaredField(name);
                field.setAccessible(true);
                return field.get(target);
            } catch (Throwable ignored) {
                // Continue through the class hierarchy.
            }
        }
        return null;
    }
}
