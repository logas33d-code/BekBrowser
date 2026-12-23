package uz.bek.browser;

import android.app.Activity;
import android.app.AlertDialog;
import android.text.InputType;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;

import org.mozilla.geckoview.GeckoResult;
import org.mozilla.geckoview.GeckoSession;

import java.util.ArrayList;
import java.util.List;

/**
 * Диалоги, которые просит страница: alert/confirm/prompt и выпадающие списки (&lt;select&gt;).
 * Без этого делегата GeckoView молча игнорирует такие элементы.
 */
final class BrowserPrompts implements GeckoSession.PromptDelegate {

    private final Activity activity;

    BrowserPrompts(Activity activity) {
        this.activity = activity;
    }

    @Override
    public GeckoResult<PromptResponse> onAlertPrompt(GeckoSession session, AlertPrompt prompt) {
        final GeckoResult<PromptResponse> res = new GeckoResult<>();
        new Glass.Builder(activity)
                .setTitle(prompt.title)
                .setMessage(prompt.message)
                .setPositiveButton(android.R.string.ok, null)
                .setOnDismissListener(d -> res.complete(prompt.dismiss()))
                .show();
        return res;
    }

    @Override
    public GeckoResult<PromptResponse> onButtonPrompt(GeckoSession session, ButtonPrompt prompt) {
        final GeckoResult<PromptResponse> res = new GeckoResult<>();
        final boolean[] done = {false};
        new Glass.Builder(activity)
                .setTitle(prompt.title)
                .setMessage(prompt.message)
                .setPositiveButton(android.R.string.ok, (d, w) -> {
                    done[0] = true;
                    res.complete(prompt.confirm(ButtonPrompt.Type.POSITIVE));
                })
                .setNegativeButton(android.R.string.cancel, (d, w) -> {
                    done[0] = true;
                    res.complete(prompt.confirm(ButtonPrompt.Type.NEGATIVE));
                })
                .setOnDismissListener(d -> {
                    if (!done[0]) {
                        res.complete(prompt.dismiss());
                    }
                })
                .show();
        return res;
    }

    @Override
    public GeckoResult<PromptResponse> onTextPrompt(GeckoSession session, TextPrompt prompt) {
        final GeckoResult<PromptResponse> res = new GeckoResult<>();
        final boolean[] done = {false};
        final EditText input = new EditText(activity);
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        input.setImeOptions(EditorInfo.IME_FLAG_NO_EXTRACT_UI | EditorInfo.IME_FLAG_NO_FULLSCREEN);
        input.setSingleLine(true);
        if (prompt.defaultValue != null) {
            input.setText(prompt.defaultValue);
        }
        new Glass.Builder(activity)
                .setTitle(prompt.title)
                .setMessage(prompt.message)
                .setView(input)
                .setPositiveButton(android.R.string.ok, (d, w) -> {
                    done[0] = true;
                    res.complete(prompt.confirm(input.getText().toString()));
                })
                .setNegativeButton(android.R.string.cancel, null)
                .setOnDismissListener(d -> {
                    if (!done[0]) {
                        res.complete(prompt.dismiss());
                    }
                })
                .show();
        return res;
    }

    @Override
    public GeckoResult<PromptResponse> onChoicePrompt(GeckoSession session, ChoicePrompt prompt) {
        final GeckoResult<PromptResponse> res = new GeckoResult<>();
        final boolean[] done = {false};
        final List<ChoicePrompt.Choice> flat = new ArrayList<>();
        final List<String> labels = new ArrayList<>();
        flatten(prompt.choices, flat, labels, "");
        final String[] items = labels.toArray(new String[0]);

        AlertDialog.Builder b = new Glass.Builder(activity).setTitle(prompt.title);

        if (prompt.type == ChoicePrompt.Type.MULTIPLE) {
            final boolean[] checked = new boolean[flat.size()];
            for (int i = 0; i < flat.size(); i++) {
                checked[i] = flat.get(i).selected;
            }
            b.setMultiChoiceItems(items, checked, (d, which, isChecked) -> checked[which] = isChecked);
            b.setPositiveButton(android.R.string.ok, (d, w) -> {
                done[0] = true;
                List<String> ids = new ArrayList<>();
                for (int i = 0; i < flat.size(); i++) {
                    if (checked[i]) {
                        ids.add(flat.get(i).id);
                    }
                }
                res.complete(prompt.confirm(ids.toArray(new String[0])));
            });
            b.setNegativeButton(android.R.string.cancel, null);
        } else {
            int selected = -1;
            for (int i = 0; i < flat.size(); i++) {
                if (flat.get(i).selected) {
                    selected = i;
                }
            }
            b.setSingleChoiceItems(items, selected, (d, which) -> {
                done[0] = true;
                res.complete(prompt.confirm(flat.get(which)));
                d.dismiss();
            });
        }

        b.setOnDismissListener(d -> {
            if (!done[0]) {
                res.complete(prompt.dismiss());
            }
        });
        b.show();
        return res;
    }

    /** Разворачивает группы (&lt;optgroup&gt;) в плоский список, пропуская разделители и недоступные пункты. */
    private static void flatten(ChoicePrompt.Choice[] choices, List<ChoicePrompt.Choice> out,
                                List<String> labels, String indent) {
        if (choices == null) {
            return;
        }
        for (ChoicePrompt.Choice c : choices) {
            if (c.separator) {
                continue;
            }
            if (c.items != null) {
                flatten(c.items, out, labels, indent + "    ");
                continue;
            }
            if (c.disabled) {
                continue;
            }
            out.add(c);
            labels.add(indent + c.label);
        }
    }
}
