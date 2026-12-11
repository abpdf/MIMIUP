package com.mimiup.studio;

import android.graphics.Color;

final class StudioColors {
    final boolean inkScreen;
    final int paper;
    final int white = Color.WHITE;
    final int rail;
    final int ink;
    final int secondary;
    final int border;
    final int strongBorder;
    final int accent;
    final int softAccent;
    final int record;
    final int accidental;
    final int[] track;

    StudioColors(boolean inkScreen) {
        this.inkScreen = inkScreen;
        paper = inkScreen ? white : 0xfff4f5f0;
        rail = inkScreen ? 0xfff6f6f6 : 0xffeaece5;
        ink = inkScreen ? Color.BLACK : 0xff1d2721;
        secondary = inkScreen ? 0xff333333 : 0xff4f5c53;
        border = inkScreen ? 0xffaaaaaa : 0xffd1d8cf;
        strongBorder = inkScreen ? 0xff4a4a4a : 0xffa8b7af;
        accent = inkScreen ? Color.BLACK : 0xff294c3d;
        softAccent = inkScreen ? 0xffe4e4e4 : 0xffdce9dd;
        record = inkScreen ? Color.BLACK : 0xffa33537;
        accidental = inkScreen ? 0xffededed : 0xffedf0ec;
        track = inkScreen
                ? new int[]{0xff282828, 0xff121212, 0xff414141, 0xff202020}
                : new int[]{0xff6b5938, 0xff356754, 0xff515f88, 0xff8a4d66};
    }
}
