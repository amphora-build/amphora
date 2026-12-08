package build.amphora.plugin;

parcelable LaunchEnvVar {
    String name;
    String value;
    /** True to mask value in host session logs. */
    boolean redacted = false;
}
