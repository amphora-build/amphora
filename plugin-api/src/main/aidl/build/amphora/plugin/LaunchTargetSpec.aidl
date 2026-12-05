package build.amphora.plugin;

parcelable LaunchTargetSpec {
    String exeRelPath;
    @nullable String workingDirRel;
    /** Static arguments, appended verbatim without a shell. */
    String[] args;
    String label;
    boolean primary = false;
}
