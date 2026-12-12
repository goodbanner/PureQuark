package com.purequark.app.feature.video.subtitle.ui;

import android.widget.CompoundButton;
import androidx.annotation.Nullable;
import java.util.function.Consumer;

/** The host switch is a FrameLayout and calls this listener with a null button. */
final class SubtitleSwitchListener implements CompoundButton.OnCheckedChangeListener {
    private final Consumer<Boolean> action;

    SubtitleSwitchListener(Consumer<Boolean> action) {
        this.action = action;
    }

    @Override
    public void onCheckedChanged(@Nullable CompoundButton buttonView, boolean isChecked) {
        // Java adds no Kotlin/SDK-derived runtime non-null check for buttonView.
        action.accept(isChecked);
    }
}
