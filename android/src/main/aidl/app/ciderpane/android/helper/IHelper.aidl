package app.ciderpane.android.helper;

/** What the app asks of its helper, which runs with the rights of Android's own debugging shell. */
interface IHelper {
    /** The installed copy of the app it was started from. Each installation and update has a path of its own. */
    String apk();

    /** Starts scrcpy with these options, instead of any that still runs. Returns its picture, sound and control connections, in that order. Without sound, only the other two. */
    ParcelFileDescriptor[] open(in String[] options);

    /** Ends scrcpy, and with it its connections. */
    void end();

    /** Puts a fresh helper from the app as it is installed now in this one's place. */
    void renew();

    void stop();

    /** Has Android remember, or forget, that the person lets the app take the sound, so that it doesn't ask after every restart. */
    void keepSound(boolean isKept);

    /** Has the app fetch what Android gives for that yes. It must be kept already. */
    void fetchSound();
}
