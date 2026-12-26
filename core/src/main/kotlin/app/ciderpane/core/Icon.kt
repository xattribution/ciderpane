package app.ciderpane.core

/** One set of line icons, each on a 24 by 24 grid. */
enum class Icon(val path: String) {
    Back("M15 5 L8 12 L15 19"),
    Plus("M12 5 V19 M5 12 H19"),
    Check("M5 12.5 L10 17.5 L19 7"),
    More("M5 12 H5.01 M12 12 H12.01 M19 12 H19.01"),
    Sound("M4 9.5 V14.5 H7.5 L12 18.5 V5.5 L7.5 9.5 Z M15.5 9 A4.2 4.2 0 0 1 15.5 15 M18 6.5 A7.8 7.8 0 0 1 18 17.5"),
    Muted("M4 9.5 V14.5 H7.5 L12 18.5 V5.5 L7.5 9.5 Z M16 9.5 L21 14.5 M21 9.5 L16 14.5"),
    FullScreen("M4 9 V4 H9 M15 4 H20 V9 M20 15 V20 H15 M9 20 H4 V15"),
    Window("M9 4 V9 H4 M20 9 H15 V4 M15 20 V15 H20 M4 15 H9 V20"),
    Minimize("M6 12 H18"),
    Pin("M8.5 4 H15.5 M10 4 V10 L7 14 H17 L14 10 V4 M12 14 V20"),
    Screen("M3 5 H21 V16.5 H3 Z M12 16.5 V20 M8 20 H16"),
    Control("M6 14 L12 8 L18 14"),
    Command("M9 9 V6.5 A2.5 2.5 0 1 0 6.5 9 H17.5 A2.5 2.5 0 1 0 15 6.5 V17.5 A2.5 2.5 0 1 0 17.5 15 H6.5 A2.5 2.5 0 1 0 9 17.5 Z"),
    Close("M6 6 L18 18 M18 6 L6 18"),
    Keyboard("M3 6.5 H21 V17.5 H3 Z M7 10.2 H7.01 M10.3 10.2 H10.31 M13.7 10.2 H13.71 M17 10.2 H17.01 M8 14 H16"),
    Trackpad("M4 5 H20 V19 H4 Z M4 14.5 H20 M12 14.5 V19"),
    Finger("M9 13 V5.5 A1.7 1.7 0 0 1 12.4 5.5 V11 L17 12.2 A2 2 0 0 1 18.5 14.4 L17.8 18 A3 3 0 0 1 14.9 20.5 H12.5 A4 4 0 0 1 9.3 18.9 L6 14.6 A1.5 1.5 0 0 1 8.2 12.6 Z"),
}
