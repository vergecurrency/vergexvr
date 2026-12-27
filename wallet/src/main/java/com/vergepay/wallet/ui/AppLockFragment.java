package com.vergepay.wallet.ui;

import android.app.Activity;
import android.os.Bundle;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.biometric.BiometricManager;
import androidx.biometric.BiometricPrompt;
import androidx.core.content.ContextCompat;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.Toast;

import com.vergepay.wallet.R;
import com.vergepay.wallet.WalletApplication;
import com.vergepay.wallet.util.Crypto;

public class AppLockFragment extends Fragment {

    private Button fingerPrintButton;
    private Button pincodeButton;
    private Button skipButton;
    private BiometricPrompt biometricPrompt;
    private String pincode;
    private boolean includeFingerprint = false;
	private AppLockListener lockListener;

    public static AppLockFragment newInstance(Bundle args) {
        AppLockFragment lockFragment = new AppLockFragment();
        lockFragment.setArguments(args);
        return lockFragment;
    }

    @Nullable
    @Override
    public View onCreateView(LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        View view = inflater.inflate(R.layout.fragment_app_lock, container, false);
        fingerPrintButton = view.findViewById(R.id.fingerprint_button);
        pincodeButton = view.findViewById(R.id.pincode_button);
        skipButton = view.findViewById(R.id.skip_button);

        pincodeButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                includeFingerprint = false;
                setupPincode();
            }
        });

        biometricPrompt = new BiometricPrompt(this, ContextCompat.getMainExecutor(requireContext()),
                new BiometricPrompt.AuthenticationCallback() {
                    @Override
                    public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult result) {
                        if (!isResumed() || getParentFragmentManager().isStateSaved()) return;
                        includeFingerprint = true;
                        setupPincode();
                    }

                    @Override
                    public void onAuthenticationError(int code, CharSequence message) {
                        if (isAdded() && code != BiometricPrompt.ERROR_NEGATIVE_BUTTON
                                && code != BiometricPrompt.ERROR_USER_CANCELED) {
                            Toast.makeText(requireContext(), message, Toast.LENGTH_SHORT).show();
                        }
                    }
                });
        int availability = getResources().getBoolean(R.bool.wallet_meta_variant)
                ? BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE
                : BiometricManager.from(requireContext())
                .canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG);
        fingerPrintButton.setEnabled(availability == BiometricManager.BIOMETRIC_SUCCESS
                || availability == BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED);

        fingerPrintButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                setupFingerprint();
            }
        });

        skipButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                lockListener.onAppLockResult(getArguments());

            }
        });

        return view;
    }

    private void setupFingerprint() {
        if (BiometricManager.from(requireContext()).canAuthenticate(
                BiometricManager.Authenticators.BIOMETRIC_STRONG) != BiometricManager.BIOMETRIC_SUCCESS) {
            Toast.makeText(requireContext(), R.string.error_no_fingerprints, Toast.LENGTH_LONG).show();
            return;
        }
        biometricPrompt.authenticate(new BiometricPrompt.PromptInfo.Builder()
                .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
                .setTitle(getString(R.string.add_fingerprint_label))
                .setNegativeButtonText(getString(R.string.button_cancel))
                .build());
    }

    private void setupPincode() {
        final EnterPincodeFragment enterPincodeFragment = new EnterPincodeFragment();
        enterPincodeFragment.setResultCallback(new EnterPincodeFragment.Callback() {
            @Override
            public void onResult(String pincode) {
                AppLockFragment.this.pincode = pincode;

                String hashMD5 = Crypto.hashMD5(pincode);

                ((WalletApplication) getActivity().getApplication()).getConfiguration().setPincodeHash(hashMD5);
                ((WalletApplication) getActivity().getApplication()).getConfiguration().setFingerprintEnabled(includeFingerprint);
				
                lockListener.onAppLockResult(getArguments());
            }
        });

        enterPincodeFragment.show(getFragmentManager(), null);
    }
	
	@Override
    public void onAttach(Activity activity) {
        super.onAttach(activity);

        try {
            lockListener = (AppLockListener) activity;
        } catch (ClassCastException e) {
            throw new ClassCastException("Activity must implement " + AppLockListener.class.getCanonicalName());
        }
    }

    public interface AppLockListener {

        void onAppLockResult(Bundle args);
    }
}