package com.vergepay.wallet.ui.dialogs;

import android.app.Dialog;
import android.os.AsyncTask;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.fragment.app.DialogFragment;
import com.vergepay.core.wallet.Wallet;
import com.vergepay.core.wallet.WalletAccount;
import com.vergepay.core.wallet.WalletPocketHD;
import com.vergepay.core.wallet.families.bitcoin.BitAddress;
import com.vergepay.wallet.Constants;
import com.vergepay.wallet.R;
import com.vergepay.wallet.WalletApplication;
import com.vergepay.wallet.ui.DialogBuilder;
import org.spongycastle.crypto.params.KeyParameter;
import java.nio.CharBuffer;
import java.util.Arrays;
import java.lang.ref.WeakReference;

/** Unlocks only on explicit user action; no password or seed is passed in fragment arguments. */
public final class PqReceiveDialog extends DialogFragment {
    public interface Listener {
        void onPqAddressReady(BitAddress address, boolean migration);
    }
    private EditText password;
    private EditText recoveryPassphrase;
    private WalletPocketHD account;
    private PreparingTask task;

    public static PqReceiveDialog create(String accountId, boolean fresh) {
        return create(accountId, fresh, false);
    }

    public static PqReceiveDialog create(String accountId, boolean fresh, boolean migration) {
        PqReceiveDialog dialog = new PqReceiveDialog();
        Bundle args = new Bundle();
        args.putString(Constants.ARG_ACCOUNT_ID, accountId);
        args.putBoolean("fresh", fresh);
        args.putBoolean("migration", migration);
        dialog.setArguments(args);
        return dialog;
    }

    @NonNull @Override public Dialog onCreateDialog(Bundle state) {
        WalletApplication app = (WalletApplication) requireActivity().getApplication();
        WalletAccount candidate = app.getAccount(requireArguments().getString(Constants.ARG_ACCOUNT_ID));
        if (!(candidate instanceof WalletPocketHD)) throw new IllegalStateException("Unsupported PQ account");
        account = (WalletPocketHD) candidate;
        View view = getLayoutInflater().inflate(R.layout.pq_receive_dialog, new android.widget.FrameLayout(requireContext()), false);
        password = view.findViewById(R.id.pq_wallet_password);
        recoveryPassphrase = view.findViewById(R.id.pq_recovery_passphrase);
        view.findViewById(R.id.pq_password_row).setVisibility(account.isEncrypted() ? View.VISIBLE : View.GONE);
        view.findViewById(R.id.pq_passphrase_row).setVisibility(account.hasPqKeys() ? View.GONE : View.VISIBLE);
        setCancelable(false);
        int title = requireArguments().getBoolean("migration")
                ? R.string.pq_migration_prepare_title : R.string.pq_receive_title;
        return new DialogBuilder(requireContext()).setTitle(title).setView(view)
                .setNegativeButton(R.string.button_cancel, (dialog, which) -> dismiss())
                .setPositiveButton(R.string.button_ok, null).create();
    }

    @Override public void onStart() {
        super.onStart();
        if (!account.isPqActivated()) {
            dismissAllowingStateLoss();
            return;
        }
        getDialog().getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        ((androidx.appcompat.app.AlertDialog) getDialog()).getButton(android.content.DialogInterface.BUTTON_POSITIVE)
                .setOnClickListener(view -> prepare());
    }

    private void prepare() {
        if (task != null) return;
        char[] unlock = password.getText().toString().toCharArray();
        char[] phrase = recoveryPassphrase.getText().toString().toCharArray();
        final boolean fresh = requireArguments().getBoolean("fresh");
        password.setText("");
        recoveryPassphrase.setText("");
        androidx.appcompat.app.AlertDialog dialog = (androidx.appcompat.app.AlertDialog) getDialog();
        dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setEnabled(false);
        dialog.getButton(android.content.DialogInterface.BUTTON_NEGATIVE).setEnabled(false);
        dialog.setTitle(R.string.pq_preparing);
        task = new PreparingTask(this, account, unlock, phrase, fresh);
        task.executeOnExecutor(AsyncTask.THREAD_POOL_EXECUTOR);
    }

    private void prepared(BitAddress result) {
        task = null;
        if (!isAdded() || getDialog() == null) { account.closePqDiscovery(); return; }
        androidx.appcompat.app.AlertDialog dialog = (androidx.appcompat.app.AlertDialog) getDialog();
        if (result == null) {
            dialog.setTitle(R.string.pq_receive_title);
            TextView error = dialog.findViewById(R.id.pq_form_error);
            error.setText(R.string.pq_unlock_failed);
            error.setVisibility(View.VISIBLE);
            dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setEnabled(true);
            dialog.getButton(android.content.DialogInterface.BUTTON_NEGATIVE).setEnabled(true);
            return;
        }
        if (getParentFragment() instanceof Listener) {
            ((Listener) getParentFragment()).onPqAddressReady(
                    result, requireArguments().getBoolean("migration"));
        }
        dismissAllowingStateLoss();
    }

    private static final class PreparingTask extends AsyncTask<Void, Void, BitAddress> {
        private final WeakReference<PqReceiveDialog> owner;
        private final WalletPocketHD account;
        private final char[] unlock, phrase;
        private final boolean fresh;

        PreparingTask(PqReceiveDialog owner, WalletPocketHD account, char[] unlock, char[] phrase, boolean fresh) {
            this.owner = new WeakReference<>(owner);
            this.account = account;
            this.unlock = unlock;
            this.phrase = phrase;
            this.fresh = fresh;
        }

        @Override protected BitAddress doInBackground(Void... ignored) {
            KeyParameter key = null;
            try {
                if (isCancelled() || !account.isPqAvailable()) return null;
                Wallet wallet = account.getWallet();
                if (account.isEncrypted()) key = account.getKeyCrypter().deriveKey(CharBuffer.wrap(unlock));
                if (isCancelled()) return null;
                if (!account.hasPqKeys()) wallet.enablePqAccount(account.getId(), key, new String(phrase));
                return account.getPqReceiveAddress(key, fresh);
            } catch (RuntimeException failure) {
                return null;
            } finally {
                Arrays.fill(unlock, '\0');
                Arrays.fill(phrase, '\0');
                if (key != null) Arrays.fill(key.getKey(), (byte) 0);
            }
        }

        @Override protected void onPostExecute(BitAddress result) {
            PqReceiveDialog fragment = owner.get();
            if (fragment == null) account.closePqDiscovery();
            else fragment.prepared(result);
        }

        @Override protected void onCancelled() {
            Arrays.fill(unlock, '\0');
            Arrays.fill(phrase, '\0');
            account.closePqDiscovery();
            PqReceiveDialog fragment = owner.get();
            if (fragment != null) fragment.task = null;
        }
    }

    @Override public void onDestroyView() {
        if (task != null) task.cancel(false);
        super.onDestroyView();
    }
}
