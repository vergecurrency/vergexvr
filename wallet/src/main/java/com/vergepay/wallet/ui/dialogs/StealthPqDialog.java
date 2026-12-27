// Copyright (c) 2026 The Verge developers. MIT license.
package com.vergepay.wallet.ui.dialogs;

import androidx.core.content.res.ResourcesCompat;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PersistableBundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.fragment.app.DialogFragment;
import androidx.fragment.app.FragmentManager;

import com.vergepay.core.coins.Value;
import com.vergepay.core.pq.PqNetwork;
import com.vergepay.core.pq.StealthPqRecipient;
import com.vergepay.core.wallet.StealthPqWallet;
import com.vergepay.core.wallet.WalletAccount;
import com.vergepay.core.wallet.WalletPocketHD;
import com.vergepay.core.wallet.families.bitcoin.BitSendRequest;
import com.vergepay.wallet.Constants;
import com.vergepay.wallet.R;
import com.vergepay.wallet.WalletApplication;
import com.vergepay.wallet.ui.DialogBuilder;
import org.spongycastle.crypto.params.KeyParameter;

import java.nio.CharBuffer;
import java.util.Arrays;

public final class StealthPqDialog extends DialogFragment {
    private static final String TAG = "stealth_pq";
    private final Handler ui = new Handler(Looper.getMainLooper());
    private WalletApplication app;
    private WalletPocketHD account;
    private TextView status, code;
    private View indexProgress;
    private EditText password, amount;
    private Button action, copy;
    private StealthQrView qr;
    private String networkName;
    private String recipient;
    private BitSendRequest review;
    private androidx.appcompat.app.AlertDialog registrationReview;
    private Thread worker;
    private int generation;
    private boolean registrationAvailable;
    private boolean autoCheckPending;

    public static boolean isCode(String input) {
        if (input == null) return false;
        String s = input.trim();
        return s.startsWith("vergetestspq") || s.startsWith("vergespqmain") || s.startsWith("vergespqreg3");
    }

    public static void open(FragmentManager manager, WalletAccount account, String code) {
        if (manager.isStateSaved() || manager.findFragmentByTag(TAG) != null) return;
        StealthPqDialog dialog = new StealthPqDialog();
        Bundle args = new Bundle();
        if (account != null) args.putString(Constants.ARG_ACCOUNT_ID, account.getId());
        args.putBoolean("sending", code != null);
        dialog.setArguments(args);
        // Do not persist the registration read capability in activity state.
        dialog.recipient = code;
        dialog.show(manager, TAG);
    }

    private boolean sending() { return requireArguments().getBoolean("sending"); }

    @NonNull @Override public Dialog onCreateDialog(Bundle state) {
        app = (WalletApplication) requireActivity().getApplication();
        String id = requireArguments().getString(Constants.ARG_ACCOUNT_ID);
        WalletAccount candidate = id == null ? null : app.getAccount(id);
        if (!(candidate instanceof WalletPocketHD) || !((WalletPocketHD) candidate).isStealthPqActivated()) {
            return new DialogBuilder(requireContext()).setMessage(R.string.address_error)
                    .setNegativeButton(android.R.string.cancel, null).create();
        }
        account = (WalletPocketHD) candidate;
        PqNetwork network = PqNetwork.forCoinId(account.getCoinType().getId());
        networkName = getString(network == PqNetwork.TEST ? R.string.stealth_network_testnet
                : R.string.pref_network_mainnet);
        boolean valid = true;
        if (sending()) {
            try (StealthPqRecipient ignored = StealthPqRecipient.decode(network, recipient)) {
                // Always validate before displaying a scanned code.
            } catch (IllegalArgumentException invalid) { valid = false; }
        }
        DialogBuilder dialog = new DialogBuilder(requireContext());
        dialog.setTitle(getString(R.string.stealth_open) + " · " + networkName);
        dialog.setNegativeButton(android.R.string.cancel, null);
        if (!valid) return dialog.setMessage(R.string.stealth_invalid).create();
        if (!sending() && !account.hasPqKeys()) return dialog.setMessage(R.string.stealth_enable).create();

        Context context = dialog.getContext();
        ScrollView scroll = new ScrollView(context);
        LinearLayout panel = new LinearLayout(context);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setGravity(Gravity.CENTER_HORIZONTAL);
        int p = Math.round(context.getResources().getDisplayMetrics().density * 18);
        panel.setPadding(p, p / 2, p, 0);
        scroll.addView(panel);
        indexProgress = getLayoutInflater().inflate(R.layout.stealth_index_progress, panel, false);
        panel.addView(indexProgress);
        qr = new StealthQrView(context);
        qr.setContentDescription(getString(R.string.stealth_qr_description));
        qr.setVisibility(View.GONE);
        panel.addView(qr);
        status = new TextView(context);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        status.setText(sending() ? R.string.stealth_send : R.string.stealth_receive);
        status.setPadding(0, p / 2, 0, p / 2);
        panel.addView(status);
        code = new TextView(context);
        code.setTypeface(ResourcesCompat.getFont(code.getContext(), R.font.jetbrains_mono));
        code.setTextSize(13);
        code.setText(recipient);
        code.setSaveEnabled(false);
        code.setVisibility(sending() ? View.VISIBLE : View.GONE);
        panel.addView(code);
        copy = new Button(context);
        copy.setText(R.string.stealth_copy);
        copy.setVisibility(View.GONE);
        copy.setOnClickListener(v -> copyCode());
        panel.addView(copy);
        amount = new EditText(context);
        amount.setHint(R.string.stealth_amount);
        amount.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        amount.setVisibility(sending() ? View.VISIBLE : View.GONE);
        amount.setSaveEnabled(false);
        panel.addView(amount);
        password = new EditText(context);
        password.setHint(R.string.pq_wallet_password);
        password.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        password.setSaveEnabled(false);
        if (Build.VERSION.SDK_INT >= 26) password.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        password.setVisibility(account.isEncrypted() ? View.VISIBLE : View.GONE);
        panel.addView(password);
        action = new Button(context);
        autoCheckPending = !sending() && !account.isEncrypted();
        action.setText(sending() ? R.string.stealth_prepare
                : account.isEncrypted() ? R.string.unlock_wallet_title : R.string.button_retry);
        action.setVisibility(autoCheckPending ? View.GONE : View.VISIBLE);
        action.setOnClickListener(v -> {
            if (review == null) prepare();
            else if (sending()) broadcast(review);
            else confirmRegistration();
        });
        panel.addView(action);
        return dialog.setView(scroll).create();
    }

    @Override public void onStart() {
        super.onStart();
        requireDialog().getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        if (autoCheckPending) {
            autoCheckPending = false;
            prepare();
        }
    }

    private void copyCode() {
        ClipboardManager clipboard = (ClipboardManager) requireContext().getSystemService(Context.CLIPBOARD_SERVICE);
        ClipData clip = ClipData.newPlainText("StealthPQ", code.getText());
        if (Build.VERSION.SDK_INT >= 24) {
            PersistableBundle extras = new PersistableBundle();
            extras.putBoolean("android.content.extra.IS_SENSITIVE", true);
            clip.getDescription().setExtras(extras);
        }
        clipboard.setPrimaryClip(clip);
        if (Build.VERSION.SDK_INT < 33) Toast.makeText(requireContext(), R.string.stealth_copied, Toast.LENGTH_SHORT).show();
    }

    private boolean ready() {
        if (app.getAccount(account.getId()) == account && account.isStealthPqReady()) return true;
        status.setText(R.string.stealth_unavailable);
        return false;
    }

    private boolean active(int token) {
        return generation == token && isAdded() && getDialog() != null;
    }

    private void setChecking(boolean checking) {
        indexProgress.setVisibility(checking ? View.VISIBLE : View.GONE);
        status.setGravity(checking ? Gravity.CENTER_HORIZONTAL : Gravity.START);
        action.setVisibility(checking ? View.GONE : View.VISIBLE);
        password.setVisibility(!checking && account.isEncrypted() ? View.VISIBLE : View.GONE);
    }

    private void prepare() {
        if (!ready()) {
            action.setVisibility(View.VISIBLE);
            return;
        }
        final Value value;
        try {
            String text = amount.getText().toString().trim().replace(',', '.');
            if (sending() && !text.matches("[0-9]{1,11}(\\.[0-9]{1,6})?")) throw new IllegalArgumentException();
            value = sending() ? Value.parse(account.getCoinType(), text) : null;
            if (value != null && !value.isPositive()) throw new IllegalArgumentException();
        } catch (RuntimeException invalid) {
            status.setText(R.string.stealth_amount_invalid);
            return;
        }
        char[] chars = new char[password.length()];
        password.getText().getChars(0, chars.length, chars, 0);
        password.getText().clear();
        amount.setEnabled(false);
        setChecking(true);
        status.setText(R.string.stealth_searching);
        int token = ++generation;
        String target = recipient;
        boolean lookupOnly = !sending() && !registrationAvailable;
        worker = new Thread(() -> {
            KeyParameter key = null;
            try {
                if (account.isEncrypted()) key = account.getKeyCrypter().deriveKey(CharBuffer.wrap(chars));
                StealthPqWallet result = StealthPqWallet.prepare(account, key, target, value, lookupOnly);
                ui.post(() -> { if (active(token)) prepared(result, value); });
            } catch (Exception failure) {
                ui.post(() -> {
                    if (!active(token)) return;
                    worker = null;
                    status.setText(account.isStealthPqReady() ? R.string.stealth_retry : R.string.stealth_unavailable);
                    setChecking(false);
                    amount.setEnabled(true);
                });
            } finally {
                Arrays.fill(chars, '\0');
                if (key != null) Arrays.fill(key.getKey(), (byte) 0);
            }
        }, "StealthPQ-check");
        worker.start();
    }

    private void prepared(StealthPqWallet result, Value value) {
        worker = null;
        setChecking(false);
        review = result.review;
        if (review != null) {
            String fee = review.fee.toFriendlyString();
            status.setText(sending() ? getString(R.string.stealth_payment, value.toFriendlyString(), fee, networkName)
                    : getString(R.string.stealth_register, fee));
            action.setText(sending() ? R.string.stealth_confirm_send : R.string.stealth_confirm_register);
            password.setVisibility(View.GONE);
            amount.setVisibility(View.GONE);
        } else if (result.pending) {
            status.setText(R.string.stealth_pending);
            action.setVisibility(View.GONE);
            password.setVisibility(View.GONE);
        } else if (result.code == null) {
            registrationAvailable = true;
            status.setText(R.string.stealth_receive);
            action.setText(R.string.stealth_review_registration);
        } else {
            status.setText(account.isEncrypted() ? R.string.stealth_received_locked : R.string.stealth_received);
            password.setVisibility(View.GONE);
            action.setVisibility(View.GONE);
            code.setText(result.code);
            code.setVisibility(View.VISIBLE);
            copy.setVisibility(View.VISIBLE);
            qr.display(result.code);
        }
    }

    private void confirmRegistration() {
        if (registrationReview != null || !ready()) return;
        final BitSendRequest signed = review;
        final int token = generation;
        String fee = signed.fee.toFriendlyString();
        // The record is a zero-value output. All other outputs return change to this account.
        registrationReview = new DialogBuilder(requireContext())
                .setTitle(R.string.stealth_registration_title)
                .setMessage(getString(R.string.stealth_registration_cost, fee, networkName))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.stealth_confirm_transaction, (d, which) -> {
                    if (d == registrationReview && active(token) && isResumed()) broadcast(signed);
                }).create();
        registrationReview.setOnDismissListener(d -> {
            if (registrationReview == d) registrationReview = null;
        });
        registrationReview.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        registrationReview.show();
    }

    private void broadcast(BitSendRequest signed) {
        if (signed == null || signed != review || !ready()) return;
        review = null;
        action.setEnabled(false);
        status.setText(R.string.stealth_broadcasting);
        int token = ++generation;
        new Thread(() -> {
            boolean sent = false;
            try {
                sent = app.getAccount(account.getId()) == account && account.isStealthPqReady()
                        && account.broadcastTxSync(signed.tx);
            } catch (Exception uncertain) {
                // A timeout may follow a successful broadcast. Never retry automatically.
            }
            final boolean success = sent;
            ui.post(() -> {
                if (!active(token)) return;
                if (!success || sending()) {
                    status.setText(success ? R.string.stealth_sent : R.string.stealth_broadcast_error);
                    action.setVisibility(View.GONE);
                } else {
                    status.setText(R.string.stealth_pending);
                    action.setVisibility(View.GONE);
                }
            });
        }, "StealthPQ-broadcast").start();
    }

    @Override public void onStop() {
        if (registrationReview != null) {
            registrationReview.dismiss();
            registrationReview = null;
        }
        super.onStop();
    }

    @Override public void onDestroyView() {
        generation++;
        if (worker != null) worker.interrupt();
        if (password != null) password.getText().clear();
        if (code != null) code.setText(null);
        if (qr != null) qr.display(null);
        recipient = null;
        review = null;
        super.onDestroyView();
    }
}
