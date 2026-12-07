# FinTrack R8 rules for the minified release build.
#
# Nothing else is needed at the moment (R8 reports no missing classes):
# - Manifest components (MainActivity, JobServices, NotificationListenerService, widget provider,
#   FileProvider) are kept by AAPT2's generated rules.
# - Room, DataStore, Compose and Firebase AI ship their own consumer rules (firebase-ai keeps
#   com.google.firebase.ai.type.** and .common.**); Room keeps the generated AppDatabase_Impl.
# - org.json is part of the Android framework; all JSON keys are string literals, no reflection.
# - BiometricLockHelper calls FingerprintManager reflectively, a framework class R8 never renames.
# - Enum valueOf()/values() (stored settings) are kept by proguard-android-optimize.txt.

# Readable stack traces in the in-app error log and in crash reports.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Error messages shown to the user include exception.javaClass.simpleName; keep those names readable.
-keepnames class * extends java.lang.Throwable
