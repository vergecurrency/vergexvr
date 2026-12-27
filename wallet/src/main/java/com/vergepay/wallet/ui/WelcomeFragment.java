package com.vergepay.wallet.ui;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import androidx.fragment.app.Fragment;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;

import com.vergepay.wallet.R;
import com.vergepay.wallet.WalletApplication;
import com.vergepay.wallet.ui.widget.IntroSmokeView;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 *
 */
public class WelcomeFragment extends Fragment {
    private static final Logger log = LoggerFactory.getLogger(WelcomeFragment.class);
    private static final long INTRO_ANIMATION_DURATION_MS = 450L;

    private Listener listener;
    private ImageView introLogo;
    private IntroSmokeView introSmoke;

    public WelcomeFragment() { }

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
    }

    @Override
    public View onCreateView(LayoutInflater inflater, ViewGroup container,
                             Bundle savedInstanceState) {
        View view = inflater.inflate(R.layout.fragment_welcome, container, false);
        introLogo = view.findViewById(R.id.intro_logo);
        introSmoke = view.findViewById(R.id.intro_smoke);

        view.findViewById(R.id.create_wallet).setOnClickListener(getOnCreateListener());
        view.findViewById(R.id.restore_wallet).setOnClickListener(getOnRestoreListener());
        View settings = view.findViewById(R.id.welcome_settings);
        if (((WalletApplication) requireActivity().getApplication()).getWallet() == null) {
            settings.setVisibility(View.VISIBLE);
            settings.setOnClickListener(v -> startActivity(new Intent(requireContext(), SettingsActivity.class)));
        }

        return view;
    }

    @Override
    public void onStart() {
        super.onStart();
        startIntroAnimation();
    }

    @Override
    public void onStop() {
        if (introSmoke != null) {
            introSmoke.stop();
        }
        if (introLogo != null) {
            introLogo.animate().cancel();
            introLogo.clearAnimation();
        }
        super.onStop();
    }

    private void startIntroAnimation() {
        if (introLogo == null) return;

        introSmoke.start();
        introLogo.setAlpha(0f);
        introLogo.setScaleX(0.96f);
        introLogo.setScaleY(0.96f);
        introLogo.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(INTRO_ANIMATION_DURATION_MS)
                .start();
    }

    private View.OnClickListener getOnCreateListener() {
        return new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                log.info("Clicked create new wallet");
                if (listener != null) {
                    listener.onCreateNewWallet();
                }
            }
        };
    }

    private View.OnClickListener getOnRestoreListener() {
        return new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                log.info("Clicked restore wallet");
                if (listener != null) {
                    listener.onRestoreWallet();
                }
            }
        };
    }

    @Override
    public void onAttach(final Context context) {
        super.onAttach(context);
        try {
            listener = (Listener) context;
        } catch (ClassCastException e) {
            throw new ClassCastException(context + " must implement " + Listener.class);
        }
    }

    @Override
    public void onDetach() {
        super.onDetach();
        listener = null;
    }

    public interface Listener {
        void onCreateNewWallet();
        void onRestoreWallet();
        void onSeedCreated(String seed);
        void onSeedVerified(Bundle args);
    }
}
