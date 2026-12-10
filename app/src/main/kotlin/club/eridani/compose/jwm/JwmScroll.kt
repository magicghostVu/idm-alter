package club.eridani.compose.jwm

import androidx.compose.ui.geometry.Offset

/**
 * JWM's wheel values as Compose's `scrollDelta`.
 *
 * JWM on Windows reports a wheel turned away from the user (scroll up) as a positive `deltaY`/`deltaLines` and toward the
 * user (scroll down) as negative (`WindowWin32.cc` passes `WHEEL_DELTA` ticks through unchanged). Compose is the other way
 * round: positive y = scroll down. So y is negated; before this the lists scrolled backwards.
 *
 * Horizontal: JWM on Windows never reports `deltaX` (`WM_MOUSEHWHEEL` is not handled), so x stays 0; the `deltaLines` used
 * for x when `deltaX` is non-zero is kept as it was and has no effect today.
 */
internal fun composeScrollDelta(deltaX: Float, deltaY: Float, deltaLines: Float): Offset =
    Offset(
        x = if (deltaX != 0f) deltaLines else 0f,
        y = if (deltaY != 0f) -deltaLines else 0f,
    )
