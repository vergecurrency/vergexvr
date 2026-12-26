package com.vergepay.wallet.pq;

import android.app.Instrumentation;
import android.content.Intent;
import android.graphics.Bitmap;
import android.os.SystemClock;
import android.view.View;
import android.widget.EditText;
import android.widget.TextView;
import androidx.appcompat.app.AlertDialog;
import androidx.fragment.app.DialogFragment;
import androidx.fragment.app.Fragment;
import androidx.test.platform.app.InstrumentationRegistry;
import com.vergepay.core.coins.VergeMain;
import com.vergepay.core.pq.PqNetwork;
import com.vergepay.core.wallet.Wallet;
import com.vergepay.core.wallet.WalletPocketHD;
import com.vergepay.core.wallet.families.bitcoin.BitAddress;
import com.vergepay.wallet.R;
import com.vergepay.wallet.WalletApplication;
import com.vergepay.wallet.ui.AddressRequestFragment;
import com.vergepay.wallet.ui.WalletActivity;
import com.vergepay.wallet.ui.dialogs.PqReceiveDialog;
import java.io.File;
import java.io.FileOutputStream;
import org.bitcoinj.crypto.DeterministicHierarchy;
import org.bitcoinj.crypto.DeterministicKey;
import org.bitcoinj.crypto.KeyCrypterScrypt;
import org.junit.Test;
import static org.junit.Assert.*;

/** Requires a disposable emulator: never overwrites an existing wallet or broadcasts anything. */
public class PqReceiveUiTest {
    private static final String PASSWORD = "public test unlock password";
    private final Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();

    private static final class LocalPocket extends WalletPocketHD {
        volatile boolean ready = true;
        LocalPocket(DeterministicKey key) { super(key, VergeMain.get(), null, null); }
        @Override public boolean isPqServerReady() { return ready; }
    }

    @Test public void receiveUnlockAndNetworkGatesNeverSubstituteALegacyAddressForPq() throws Exception {
        assertEquals("Requires -e pqDisposable true on a fresh emulator", "true",
                InstrumentationRegistry.getArguments().getString("pqDisposable"));
        WalletApplication app = (WalletApplication) instrumentation.getTargetContext().getApplicationContext();
        assertNull("Refusing to replace an existing wallet", app.getWallet());
        Wallet wallet = new Wallet("abandon abandon abandon abandon abandon abandon abandon abandon abandon "
                + "abandon abandon abandon abandon abandon abandon abandon abandon agent");
        LocalPocket pocket = new LocalPocket(new DeterministicHierarchy(wallet.getMasterKey()).get(
                VergeMain.get().getBip44Path(0), false, true));
        wallet.addAccount(pocket);
        pocket.setLastBlockSeenHeight(PqNetwork.MAIN.preparationHeight - 1);
        KeyCrypterScrypt crypter = new KeyCrypterScrypt();
        wallet.encrypt(crypter, crypter.deriveKey(PASSWORD));
        BitAddress legacy = pocket.getLegacyReceiveAddress();
        app.setWallet(wallet);
        app.getConfiguration().setTermAccepted(true);
        app.getConfiguration().touchLastAccountId(pocket.getId());
        wallet.savePqNow();
        WalletActivity activity = null;
        try {
            final WalletActivity[] launched = new WalletActivity[1];
            onUi(() -> app.startActivity(new Intent(app, WalletActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK)));
            await(() -> {
                for (android.app.Activity candidate : androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
                        .getInstance().getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED)) {
                    if (candidate instanceof WalletActivity) {
                        launched[0] = (WalletActivity) candidate;
                        return true;
                    }
                }
                return false;
            });
            activity = launched[0];
            final WalletActivity host = activity;
            onUi(() -> {
                for (Fragment fragment : host.getSupportFragmentManager().getFragments()) {
                    if (fragment instanceof DialogFragment) ((DialogFragment) fragment).dismissAllowingStateLoss();
                }
            });
            await(() -> host.findViewById(R.id.nav_receive) != null);
            onUi(() -> host.findViewById(R.id.nav_receive).performClick());
            final AddressRequestFragment[] created = new AddressRequestFragment[1];
            await(() -> {
                for (Fragment parent : host.getSupportFragmentManager().getFragments()) {
                    if (!parent.isAdded()) continue;
                    for (Fragment child : parent.getChildFragmentManager().getFragments()) {
                        if (child instanceof AddressRequestFragment && child.getView() != null) {
                            created[0] = (AddressRequestFragment) child;
                            return true;
                        }
                    }
                }
                return false;
            });
            AddressRequestFragment receive = created[0];
            onUi(() -> {
                assertEquals(View.GONE, receive.requireView().findViewById(R.id.request_address_mode).getVisibility());
                assertEquals(View.GONE, receive.requireView().findViewById(R.id.request_stealth).getVisibility());
                assertEquals(legacy.toString(), address(receive));
            });
            screenshot("receive-before-activation");
            pocket.setLastBlockSeenHeight(PqNetwork.MAIN.preparationHeight);
            onUi(() -> {
                receive.updateView();
                assertEquals(View.VISIBLE, receive.requireView().findViewById(R.id.request_address_mode).getVisibility());
                assertEquals(View.GONE, receive.requireView().findViewById(R.id.request_stealth).getVisibility());
                assertTrue(receive.requireView().findViewById(R.id.request_mode_pq).isEnabled());
                receive.requireView().findViewById(R.id.request_mode_pq).performClick();
                receive.getChildFragmentManager().executePendingTransactions();
                AlertDialog dialog = dialog(receive);
                ((EditText) dialog.findViewById(R.id.pq_wallet_password)).setText("wrong test password");
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            });
            await(() -> {
                View error = dialog(receive).findViewById(R.id.pq_form_error);
                return error != null && error.getVisibility() == View.VISIBLE;
            });
            assertFalse(pocket.hasPqKeys());
            onUi(() -> {
                AlertDialog dialog = dialog(receive);
                ((EditText) dialog.findViewById(R.id.pq_wallet_password)).setText(PASSWORD);
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            });
            await(() -> receive.getChildFragmentManager().findFragmentByTag("pq_receive") == null
                    && address(receive).startsWith("vergeqx1"));
            onUi(() -> {
                assertEquals(R.id.request_mode_pq, ((android.widget.RadioGroup) receive.requireView()
                        .findViewById(R.id.request_address_mode)).getCheckedRadioButtonId());
                assertEquals(View.VISIBLE, receive.requireView().findViewById(R.id.qr_code).getVisibility());
            });
            assertTrue(pocket.hasPqKeys());
            String first = pocket.getCurrentPqReceiveAddress().toString();
            screenshot("receive-pq");
            onUi(() -> {
                receive.requireView().findViewById(R.id.request_mode_legacy).performClick();
                assertEquals(legacy.toString(), address(receive));
                receive.requireView().findViewById(R.id.request_mode_pq).performClick();
                receive.getChildFragmentManager().executePendingTransactions();
                dialog(receive).getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
                receive.onPqAddressReady(pocket.getCurrentPqReceiveAddress());
                PqReceiveDialog.create(pocket.getId(), true).showNow(receive.getChildFragmentManager(), "pq_receive");
                assertEquals(View.GONE, dialog(receive).findViewById(R.id.pq_passphrase_row).getVisibility());
                ((EditText) dialog(receive).findViewById(R.id.pq_wallet_password)).setText(PASSWORD);
                dialog(receive).getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            });
            await(() -> receive.getChildFragmentManager().findFragmentByTag("pq_receive") == null
                    && !first.equals(address(receive)));
            assertNotEquals(first, pocket.getCurrentPqReceiveAddress().toString());
            pocket.ready = false;
            onUi(() -> {
                receive.updateView();
                assertEquals("", address(receive));
                assertEquals(View.INVISIBLE, receive.requireView().findViewById(R.id.qr_code).getVisibility());
                assertFalse(receive.requireView().findViewById(R.id.request_mode_pq).isEnabled());
            });
            screenshot("receive-pq-unavailable");
            pocket.setLastBlockSeenHeight(PqNetwork.MAIN.preparationHeight - 1);
            onUi(() -> {
                receive.updateView();
                assertEquals(View.GONE, receive.requireView().findViewById(R.id.request_address_mode).getVisibility());
                assertEquals(legacy.toString(), address(receive));
            });
        } finally {
            if (activity != null) {
                final WalletActivity host = activity;
                onUi(host::finish);
            }
            app.setEmptyWallet();
        }
    }

    private void onUi(Runnable action) { instrumentation.runOnMainSync(action); }
    private String address(AddressRequestFragment fragment) {
        return ((TextView) fragment.requireView().findViewById(R.id.request_address)).getText().toString();
    }
    private AlertDialog dialog(AddressRequestFragment fragment) {
        return (AlertDialog) ((PqReceiveDialog) fragment.getChildFragmentManager()
                .findFragmentByTag("pq_receive")).getDialog();
    }
    private interface Condition { boolean ready(); }
    private void await(Condition condition) {
        long deadline = SystemClock.elapsedRealtime() + 30_000;
        while (SystemClock.elapsedRealtime() < deadline) {
            final boolean[] done = {false};
            onUi(() -> done[0] = condition.ready());
            if (done[0]) return;
            SystemClock.sleep(100);
        }
        fail("PQ UI operation timed out");
    }
    private void screenshot(String name) throws Exception {
        // Animated screens need not become globally idle; verify their measured text after a frame settles.
        SystemClock.sleep(400);
        onUi(() -> {
            android.app.Activity current = androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
                    .getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED).iterator().next();
            TextView address = current.findViewById(R.id.request_address);
            if (address != null && address.length() > 0) {
                android.text.Layout layout = address.getLayout();
                assertNotNull(layout);
                assertEquals(address.length(), layout.getLineEnd(layout.getLineCount() - 1));
                assertTrue("Receive address is visually clipped", address.getHeight()
                        - address.getCompoundPaddingTop() - address.getCompoundPaddingBottom() >= layout.getHeight());
            }
        });
        if (!"true".equals(InstrumentationRegistry.getArguments().getString("pqScreenshots"))) return;
        Bitmap bitmap = instrumentation.getUiAutomation().takeScreenshot();
        assertNotNull(bitmap);
        File directory = instrumentation.getTargetContext().getExternalFilesDir("pq-ui-tests");
        assertNotNull(directory);
        try (FileOutputStream output = new FileOutputStream(new File(directory, name + ".png"))) {
            assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output));
        } finally { bitmap.recycle(); }
    }
}
