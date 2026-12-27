package com.vergepay.wallet.ui;

import android.text.Editable;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.ArrayAdapter;
import android.widget.AutoCompleteTextView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import androidx.lifecycle.ViewModel;

import com.vergepay.wallet.R;

import org.bitcoinj.crypto.MnemonicCode;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/** In-memory entry state only. Never put partially typed words in a saved-state bundle. */
public final class RecoveryWords extends ViewModel {
    private final String[] words = new String[24];
    int count;

    public RecoveryWords() {
        Arrays.fill(words, "");
    }

    void reset(int length) {
        Arrays.fill(words, "");
        count = length;
    }

    void replace(String[] phrase) {
        reset(phrase.length);
        System.arraycopy(phrase, 0, words, 0, phrase.length);
    }

    @Override protected void onCleared() {
        reset(0);
    }

    static boolean supported(int length) {
        return length == 12 || length == 18 || length == 24;
    }

    static String[] split(String text) {
        return text.trim().toLowerCase(Locale.ROOT).split("\\s+");
    }

    String phrase() {
        return android.text.TextUtils.join(" ", Arrays.copyOf(words, count));
    }

    static final class Grid {
        private final RecoveryWords draft;
        private final AutoCompleteTextView[] fields;
        private final TextView progress, error;
        private final List<String> dictionary = MnemonicCode.INSTANCE.getWordList();
        private boolean filling;

        Grid(RecoveryWords draft, LinearLayout container, TextView progress, TextView error) {
            this.draft = draft;
            this.progress = progress;
            this.error = error;
            fields = new AutoCompleteTextView[draft.count];
            LayoutInflater inflater = LayoutInflater.from(container.getContext());
            // Leave enough room for an eight-letter word even at larger system font sizes.
            android.content.res.Configuration config = container.getResources().getConfiguration();
            int columns = Math.max(1, Math.min(3, (int) ((config.screenWidthDp - 40) / (128 * config.fontScale))));
            LinearLayout row = null;
            for (int i = 0; i < fields.length; i++) {
                if (i % columns == 0) {
                    row = new LinearLayout(container.getContext());
                    row.setWeightSum(columns);
                    container.addView(row, LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                }
                View cell = inflater.inflate(R.layout.item_recovery_word, row, false);
                row.addView(cell);
                bind(cell, i);
            }
            updateProgress();
        }

        private void bind(View cell, int index) {
            TextView number = cell.findViewById(R.id.word_number);
            AutoCompleteTextView field = cell.findViewById(R.id.word_input);
            fields[index] = field;
            field.setId(View.generateViewId());
            number.setLabelFor(field.getId());
            number.setContentDescription(cell.getContext().getString(R.string.restore_word_label, index + 1));
            number.setText(String.format(Locale.ROOT, "%02d", index + 1));
            field.setText(draft.words[index], false);
            field.setAdapter(new ArrayAdapter<>(cell.getContext(), R.layout.item_simple, dictionary));
            field.setOnFocusChangeListener((v, focused) -> {
                cell.setBackgroundResource(focused ? R.drawable.input_focused : R.drawable.panel_bg);
                number.setTextColor(cell.getContext().getColor(focused ? R.color.accent : R.color.text_muted));
                if (!focused) markInvalid(index);
            });
            cell.setOnClickListener(v -> showInput(index));
            // The whole cell is tappable, but the editable field is its single accessibility target.
            cell.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            field.setOnItemClickListener((parent, view, position, id) -> advance(index));
            if (index == fields.length - 1) {
                field.setImeOptions((field.getImeOptions() & ~EditorInfo.IME_MASK_ACTION) | EditorInfo.IME_ACTION_DONE);
            }
            field.setOnEditorActionListener((v, action, event) -> {
                if (action != EditorInfo.IME_ACTION_NEXT && action != EditorInfo.IME_ACTION_DONE) return false;
                advance(index);
                return true;
            });
            field.addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
                @Override public void afterTextChanged(Editable s) {
                    if (filling) return;
                    error.setVisibility(View.GONE);
                    field.setTextColor(field.getContext().getColor(R.color.text_primary));
                    String text = s.toString();
                    String[] parts = split(text);
                    if (parts.length > 1 || !text.equals(text.trim())) {
                        if (index + parts.length > fields.length) {
                            setWord(index, draft.words[index]);
                            error.setText(R.string.restore_length_error);
                            error.setVisibility(View.VISIBLE);
                            return;
                        }
                        for (int i = 0; i < parts.length; i++) setWord(index + i, parts[i]);
                        updateProgress();
                        advance(index + parts.length - 1);
                    } else {
                        draft.words[index] = parts[0];
                        updateProgress();
                    }
                }
            });
        }

        private void setWord(int index, String word) {
            filling = true;
            draft.words[index] = word;
            fields[index].setText(word, false);
            fields[index].setSelection(word.length());
            fields[index].dismissDropDown();
            filling = false;
            markInvalid(index);
        }

        private void markInvalid(int index) {
            String word = draft.words[index];
            boolean invalid = !word.isEmpty() && !dictionary.contains(word);
            fields[index].setTextColor(fields[index].getContext().getColor(
                    invalid ? R.color.fg_error : R.color.text_primary));
        }

        private void updateProgress() {
            int valid = 0;
            for (int i = 0; i < fields.length; i++) {
                if (dictionary.contains(draft.words[i])) valid++;
            }
            progress.setText(String.format(Locale.ROOT, "%d / %d", valid, fields.length));
        }

        private void advance(int index) {
            if (draft.words[index].isEmpty()) return;
            if (index + 1 < fields.length) {
                focus(index + 1);
            } else {
                View field = fields[index];
                WindowInsetsControllerCompat controller = ViewCompat.getWindowInsetsController(field);
                if (controller != null) controller.hide(WindowInsetsCompat.Type.ime());
                field.clearFocus();
            }
        }

        void startInput() {
            fields[0].post(() -> {
                if (fields[0].isShown()) showInput(0);
            });
        }

        private void showInput(int index) {
            focus(index);
            WindowInsetsControllerCompat controller = ViewCompat.getWindowInsetsController(fields[index]);
            if (controller != null) controller.show(WindowInsetsCompat.Type.ime());
        }

        private void focus(int index) {
            fields[index].requestFocus();
            fields[index].selectAll();
        }

        boolean checkWords() {
            for (int i = 0; i < fields.length; i++) {
                if (!dictionary.contains(draft.words[i])) {
                    focus(i);
                    error.setText(error.getContext().getString(R.string.restore_check_word, i + 1));
                    error.setVisibility(View.VISIBLE);
                    fields[i].setError(error.getText());
                    return false;
                }
            }
            return true;
        }
    }
}
