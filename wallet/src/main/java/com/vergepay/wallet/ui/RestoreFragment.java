package com.vergepay.wallet.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.os.Bundle;
import androidx.fragment.app.DialogFragment;
import androidx.fragment.app.Fragment;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import androidx.activity.OnBackPressedCallback;
import androidx.lifecycle.ViewModelProvider;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.TextView;

import com.vergepay.core.CoreUtils;
import com.vergepay.wallet.Constants;
import com.vergepay.wallet.R;
import com.vergepay.wallet.util.Keyboard;

import org.bitcoinj.crypto.MnemonicCode;
import org.bitcoinj.crypto.MnemonicException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;

import javax.annotation.Nullable;

/**
 * A simple {@link Fragment} subclass.
 *
 */
public class RestoreFragment extends Fragment {
    private static final Logger log = LoggerFactory.getLogger(RestoreFragment.class);
    private static final int REQUEST_CODE_SCAN = 0;

    private RecoveryWords draft;
    private RecoveryWords.Grid grid;
    private final OnBackPressedCallback chooseLength = new OnBackPressedCallback(false) {
        @Override public void handleOnBackPressed() {
            Keyboard.hideKeyboard(requireActivity());
            draft.reset(0);
            renderEntry(requireView());
        }
    };
    @Nullable private String seed;
    private boolean isNewSeed;
    private TextView mnemonicError;
    private WelcomeFragment.Listener listener;
    private boolean isSeedProtected = false;
    private EditText bip39Passphrase;
    private Button skipButton;

    public static RestoreFragment newInstance() {
        return newInstance(null);
    }

    public static RestoreFragment newInstance(@Nullable String seed) {
        RestoreFragment fragment = new RestoreFragment();
        if (seed != null) {
            Bundle args = new Bundle();
            args.putString(Constants.ARG_SEED, seed);
            fragment.setArguments(args);
        }
        return fragment;
    }

    public RestoreFragment() { }

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (getArguments() != null) {
            seed = getArguments().getString(Constants.ARG_SEED);
            isNewSeed = seed != null;
        }
    }

    @Override
    public View onCreateView(LayoutInflater inflater, ViewGroup container,
                             Bundle savedInstanceState) {
        // Inflate the layout for this fragment
        View view = inflater.inflate(R.layout.fragment_restore, container, false);

        draft = new ViewModelProvider(this).get(RecoveryWords.class);
        if (isNewSeed && draft.count == 0) draft.reset(CoreUtils.parseMnemonic(seed).size());
        requireActivity().getOnBackPressedDispatcher().addCallback(getViewLifecycleOwner(), chooseLength);
        view.findViewById(R.id.scan_qr_code).setOnClickListener(v -> handleScan());
        bindLength(view, R.id.restore_length_12, 12);
        bindLength(view, R.id.restore_length_18, 18);
        bindLength(view, R.id.restore_length_24, 24);
        mnemonicError = view.findViewById(R.id.restore_message);

        bip39Passphrase = view.findViewById(R.id.bip39_passphrase);
        final View bip39PassphraseTitle = view.findViewById(R.id.bip39_passphrase_title);

        bip39Passphrase.setVisibility(View.GONE);
        bip39PassphraseTitle.setVisibility(View.GONE);

        // For existing seed
        final View bip39Info = view.findViewById(R.id.bip39_info);
        bip39Info.setVisibility(View.GONE);
        final CheckBox useBip39Checkbox = view.findViewById(R.id.use_bip39);
        if (isNewSeed) useBip39Checkbox.setVisibility(View.GONE);

        useBip39Checkbox.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                isSeedProtected = isChecked;
                if (isChecked) {
                    if (isNewSeed) skipButton.setVisibility(View.GONE);
                    bip39Info.setVisibility(View.VISIBLE);
                    bip39PassphraseTitle.setVisibility(View.VISIBLE);
                    bip39Passphrase.setVisibility(View.VISIBLE);
                } else {
                    if (isNewSeed) skipButton.setVisibility(View.VISIBLE);
                    bip39Info.setVisibility(View.GONE);
                    bip39PassphraseTitle.setVisibility(View.GONE);
                    bip39Passphrase.setVisibility(View.GONE);
                    bip39Passphrase.setText(null);
                }
            }
        });

        // Skip link
        skipButton = view.findViewById(R.id.seed_entry_skip);
        if (isNewSeed) {
            skipButton.setOnClickListener(getOnSkipListener());
            skipButton.setVisibility(View.VISIBLE);
        } else {
            skipButton.setVisibility(View.GONE);
        }

        // Next button
        view.findViewById(R.id.button_next).setOnClickListener(getOnNextListener());
        view.findViewById(R.id.button_back).setOnClickListener(getOnBackListener());

        renderEntry(view);
        return view;
    }

    private void bindLength(View view, int id, int count) {
        Button button = view.findViewById(id);
        button.setText(getResources().getQuantityString(R.plurals.restore_length, count, count));
        button.setOnClickListener(v -> {
            draft.reset(count);
            renderEntry(view);
            grid.startInput();
        });
    }

    private void renderEntry(View root) {
        boolean entering = draft.count > 0;
        chooseLength.setEnabled(entering && !isNewSeed);
        root.findViewById(R.id.restore_content).requestFocus();
        root.findViewById(R.id.coins_icon).setVisibility(entering ? View.GONE : View.VISIBLE);
        root.findViewById(R.id.restore_lengths).setVisibility(entering ? View.GONE : View.VISIBLE);
        root.findViewById(R.id.restore_entry).setVisibility(entering ? View.VISIBLE : View.GONE);
        root.findViewById(R.id.button_next).setVisibility(entering ? View.VISIBLE : View.GONE);
        ((TextView) root.findViewById(R.id.restore_title)).setText(
                entering ? R.string.seed_title : R.string.restore_wallet);
        clearError(mnemonicError);
        LinearLayout container = root.findViewById(R.id.seed);
        container.removeAllViews();
        grid = entering ? new RecoveryWords.Grid(draft, container,
                root.findViewById(R.id.restore_progress), mnemonicError) : null;
        if (!entering) ((CheckBox) root.findViewById(R.id.use_bip39)).setChecked(false);
        root.scrollTo(0, 0);
    }

    @Override public void onDestroyView() {
        grid = null;
        mnemonicError = null;
        bip39Passphrase = null;
        skipButton = null;
        super.onDestroyView();
    }

    @Override
    public void onAttach(final Context context) {
        super.onAttach(context);
        try {
            listener = (WelcomeFragment.Listener) context;
        } catch (ClassCastException e) {
            throw new ClassCastException(context
                    + " must implement " + WelcomeFragment.Listener.class);
        }
    }

    @Override
    public void onDetach() {
        super.onDetach();
        listener = null;
    }

    private View.OnClickListener getOnNextListener() {
        return new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                verifyMnemonicAndProceed();
            }
        };
    }

    private View.OnClickListener getOnSkipListener() {
        return new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                log.info("Skipping seed verification.");
                draft.reset(draft.count);
                renderEntry(requireView());
                SkipDialogFragment skipDialog = SkipDialogFragment.newInstance(seed);
                skipDialog.show(getFragmentManager(), null);
            }
        };
    }

    private View.OnClickListener getOnBackListener() {
        return new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (chooseLength.isEnabled()) {
                    chooseLength.handleOnBackPressed();
                } else if (getFragmentManager() != null && getFragmentManager().getBackStackEntryCount() > 0) {
                    getFragmentManager().popBackStack();
                } else if (getActivity() != null) {
                    getActivity().onBackPressed();
                }
            }
        };
    }

    private void verifyMnemonicAndProceed() {
        Keyboard.hideKeyboard(getActivity());
        if (verifyMnemonic()) {
            Bundle args = getArguments();
            if (args == null) args = new Bundle();

            // Do not set a BIP39 passphrase on new recovery phrases
            if (!isNewSeed && isSeedProtected) {
                args.putString(Constants.ARG_SEED_PASSWORD, bip39Passphrase.getText().toString());
            }
            args.putString(Constants.ARG_SEED, draft.phrase());
            if (listener != null) listener.onSeedVerified(args);
        }
    }

    private boolean verifyMnemonic() {
        if (grid == null || !grid.checkWords()) return false;
        String seedText = draft.phrase();
        ArrayList<String> seedWords = CoreUtils.parseMnemonic(seedText);
        boolean isSeedValid = false;
        try {
            MnemonicCode.INSTANCE.check(seedWords);
            clearError(mnemonicError);
            isSeedValid = true;
        } catch (MnemonicException.MnemonicChecksumException e) {
            setError(mnemonicError, R.string.restore_error_checksum);
        } catch (MnemonicException.MnemonicWordException e) {
            setError(mnemonicError, R.string.restore_error_words);
        } catch (MnemonicException e) {
            setError(mnemonicError, R.string.restore_error, e.getMessage());
        }

        if (isSeedValid && seed != null && !seedText.equals(seed.trim())) {
            log.info("Typed seed does not match the generated one.");
            setError(mnemonicError, R.string.restore_error_mismatch);
            isSeedValid = false;
        }
        return isSeedValid;
    }

    public static class SkipDialogFragment extends DialogFragment {

        private WelcomeFragment.Listener mListener;

        public static SkipDialogFragment newInstance(String seed) {
            SkipDialogFragment newDialog = new SkipDialogFragment();
            Bundle args = new Bundle();
            args.putString(Constants.ARG_SEED, seed);
            newDialog.setArguments(args);
            return newDialog;
        }

        @Override
        public void onAttach(Activity activity) {
            super.onAttach(activity);
            try {
                mListener = (WelcomeFragment.Listener) activity;
            } catch (ClassCastException e) {
                throw new ClassCastException(activity
                        + " must implement WelcomeFragment.OnFragmentInteractionListener");
            }
        }

        @Override
        public Dialog onCreateDialog(Bundle savedInstanceState) {
            final String seed = getArguments().getString(Constants.ARG_SEED);
            // FIXME does not look good with custom dialogs in older Samsungs
//            View dialogView = getActivity().getLayoutInflater().inflate(R.layout.skip_seed_dialog, null);
//            TextView seedView = (TextView) dialogView.findViewById(R.id.seed);
//            seedView.setText(seed);

            String dialogMessage = getResources().getString(R.string.restore_skip_info1) + "\n\n" +
                    seed + "\n\n" + getResources().getString(R.string.restore_skip_info2);
            // Use the Builder class for convenient dialog construction
            AlertDialog.Builder builder = new AlertDialog.Builder(getActivity());
            builder.setTitle(R.string.restore_skip_title)
//                   .setView(dialogView) FIXME
                   .setMessage(dialogMessage)
                   .setPositiveButton(R.string.button_skip, new DialogInterface.OnClickListener() {
                       @Override
                       public void onClick(DialogInterface dialog, int which) {
                           if (mListener != null) mListener.onSeedVerified(getArguments());
                       }
                   })
                   .setNegativeButton(R.string.button_cancel, new DialogInterface.OnClickListener() {
                       @Override
                       public void onClick(DialogInterface dialog, int which) {
                           dismiss();
                       }
                   });

            return builder.create();
        }
    }

    private void setError(TextView errorView, int messageId, Object... formatArgs) {
        setError(errorView, getResources().getString(messageId, formatArgs));
    }

    private void setError(TextView errorView, String message) {
        errorView.setText(message);
        showError(errorView);
    }

    private void showError(TextView errorView) {
        errorView.setVisibility(View.VISIBLE);
    }

    private void clearError(TextView errorView) {
        errorView.setVisibility(View.GONE);
    }

    private void handleScan() {
        startActivityForResult(new Intent(getActivity(), ScanActivity.class), REQUEST_CODE_SCAN);
    }

    @Override
    public void onActivityResult(final int requestCode, final int resultCode, final Intent intent) {
        if (requestCode == REQUEST_CODE_SCAN) {
            if (resultCode == Activity.RESULT_OK) {
                String scanned = intent == null ? null : intent.getStringExtra(ScanActivity.INTENT_EXTRA_RESULT);
                String[] words = RecoveryWords.split(scanned == null ? "" : scanned);
                if (!RecoveryWords.supported(words.length) || (isNewSeed && words.length != draft.count)) {
                    setError(mnemonicError, R.string.restore_length_error);
                    return;
                }
                draft.replace(words);
                renderEntry(requireView());
                verifyMnemonic();
            }
        }
    }
}
