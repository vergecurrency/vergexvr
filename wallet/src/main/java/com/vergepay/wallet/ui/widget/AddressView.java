package com.vergepay.wallet.ui.widget;

import androidx.core.content.res.ResourcesCompat;
import android.content.Context;
import android.content.res.TypedArray;
import android.util.AttributeSet;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.vergepay.core.util.GenericUtils;
import com.vergepay.core.wallet.AbstractAddress;
import com.vergepay.wallet.AddressBookProvider;
import com.vergepay.wallet.R;
import com.vergepay.wallet.util.WalletUtils;

/**
 * @author John L. Jegutanis
 */
public class AddressView extends LinearLayout {
    private ImageView iconView;
    private TextView addressLabelView;
    private TextView addressView;

    private boolean isMultiLine;
    private boolean isIconShown;
    private AbstractAddress address;

    public AddressView(Context context) {
        super(context);

        inflateLayout(context);
    }

    public AddressView(Context context, AttributeSet attrs) {
        super(context, attrs);

        TypedArray a = context.obtainStyledAttributes(attrs,
                R.styleable.AddressView, 0, 0);
        try {
            isMultiLine = a.getBoolean(R.styleable.AddressView_multi_line, false);
            isIconShown = a.getBoolean(R.styleable.AddressView_show_coin_icon, false);
        } finally {
            a.recycle();
        }

        inflateLayout(context);
    }

    private void inflateLayout(Context context) {
        LayoutInflater.from(context).inflate(R.layout.address, this, true);
        iconView = findViewById(R.id.icon);
        addressLabelView = findViewById(R.id.address_label);
        addressView = findViewById(R.id.address);
    }

    public void setAddressAndLabel(AbstractAddress address) {
        this.address = address;
        updateView();
    }

    public void setMultiLine(boolean isMultiLine) {
        this.isMultiLine = isMultiLine;
        updateView();
    }

    public void setIconShown(boolean isIconShown) {
        this.isIconShown = isIconShown;
        updateView();
    }

    private void updateView() {
        String label = AddressBookProvider.resolveLabel(getContext(), address);
        if (label != null) {
            addressLabelView.setText(label);
            addressLabelView.setTypeface(ResourcesCompat.getFont(addressLabelView.getContext(), R.font.space_grotesk));
            addressView.setText(
                    GenericUtils.addressSplitToGroups(address));
            addressView.setVisibility(View.VISIBLE);
        } else {
            if (isMultiLine) {
                addressLabelView.setText(
                        GenericUtils.addressSplitToGroupsMultiline(address));
            } else {
                addressLabelView.setText(
                        GenericUtils.addressSplitToGroups(address));
            }
            addressLabelView.setTypeface(ResourcesCompat.getFont(addressLabelView.getContext(), R.font.jetbrains_mono));
            addressView.setVisibility(View.GONE);
        }
        if (isIconShown) {
            iconView.setVisibility(VISIBLE);
            iconView.setContentDescription((address.getType()).getName());
            iconView.setImageResource(WalletUtils.getIconRes(address.getType()));
        } else {
            iconView.setVisibility(GONE);
        }
    }
}