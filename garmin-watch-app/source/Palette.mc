using Toybox.Graphics;
using Toybox.Lang;

//! Colours for the dial, kept readable on 1-bit screens.
//!
//! The Instinct 2 / 3 Solar / Crossover / E and the Descent G1 have a black
//! and white (1 bit per pixel) display. The device rounds every colour to
//! black or white, so the dial's green numerals came out black on black and
//! the blue horn button came out as a white disc hiding its white icon.
//! On those screens every foreground is white and every fill is black.
//! monkey.jungle picks the variant per device (excludeAnnotations), so the
//! colour watches build exactly as before.
module Palette {

    (:color)
    function isMono() as Lang.Boolean { return false; }

    (:mono)
    function isMono() as Lang.Boolean { return true; }

    //! Text, arcs and bars drawn over the black background.
    function fg(color as Lang.Number) as Lang.Number {
        return isMono() ? Graphics.COLOR_WHITE : color;
    }

    //! Tracks and button fills that sit behind a foreground.
    function fill(color as Lang.Number) as Lang.Number {
        return isMono() ? Graphics.COLOR_BLACK : color;
    }
}
