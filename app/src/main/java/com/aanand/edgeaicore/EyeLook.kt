package com.aanand.edgeaicore

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes

/**
 * The secret box's eye: the plain eye and "Show token" while the token is hidden; the eye with a line through it and
 * "Hide token" while it shows (the design icon set's `eye` and `eye-off`), as the button says what pressing it does.
 */
data class EyeLook(@DrawableRes val icon: Int, @StringRes val name: Int) {
    companion object {
        fun of(shown: Boolean): EyeLook = if (shown) EyeLook(R.drawable.ic_eye_off, R.string.hide_token) else EyeLook(R.drawable.ic_eye, R.string.show_token)
    }
}
