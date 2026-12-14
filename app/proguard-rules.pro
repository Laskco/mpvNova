# AppCompat instantiates this class by its name in the theme.
-keep class app.mpvnova.player.OutlinedAppCompatViewInflater {
    public <init>();
}

# RecyclerView instantiates this LayoutManager by name from XML layouts.
-keep class app.mpvnova.player.TvWeightedLinearLayoutManager {
    public <init>(android.content.Context);
    public <init>(android.content.Context, android.util.AttributeSet, int, int);
}

# Native callbacks are reached through JNI rather than Java references.
-keep class app.mpvnova.player.MPVLib {
    *;
}

# smbj (SMB2/SMB3 client) + mbassador event bus + BouncyCastle lightweight crypto.
-keep class com.hierynomus.** { *; }
-dontwarn com.hierynomus.**
-keep class net.engio.mbassy.** { *; }
-keepclassmembers class * {
    @net.engio.mbassy.listener.Handler *;
}
-dontwarn net.engio.mbassy.**
-dontwarn javax.el.**
-keep class org.bouncycastle.crypto.** { *; }
-keep class org.bouncycastle.asn1.** { *; }
-keep class org.bouncycastle.util.** { *; }
-dontwarn org.bouncycastle.**
-dontwarn org.slf4j.**
-dontwarn javax.naming.**
-dontwarn javax.security.auth.kerberos.**
-dontwarn org.ietf.jgss.**
