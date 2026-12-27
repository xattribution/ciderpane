package app.ciderpane.android.helper;

/** What the app asks of its helper, which runs with the rights of Android's own debugging shell. */
interface IHelper {
    /** The app version it was started from. */
    int version();

    /** Starts scrcpy with these options. Returns its picture, sound and control connections, in that order. */
    ParcelFileDescriptor[] open(in String[] options);

    /** Puts a fresh helper from the app as it is installed now in this one's place. */
    void renew();

    void stop();
}
