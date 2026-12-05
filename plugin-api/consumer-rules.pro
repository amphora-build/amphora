# The AIDL wire protocol needs no keep rules: generated stubs use a literal
# DESCRIPTOR, constant transaction codes and direct CREATOR references, so R8
# may rename or strip freely on both sides of the Binder. Only the framework's
# reflective unparceling (Parcel.readParcelable, e.g. a host keeping a DTO in an
# Intent or saved state) looks CREATOR up by name.
-keepclassmembers class build.amphora.plugin.** implements android.os.Parcelable {
    public static final android.os.Parcelable$Creator CREATOR;
}
