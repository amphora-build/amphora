// Structured parcelables: fields are only ever appended, with defaults; no Bundle fields.
package build.amphora.plugin;

parcelable HostInfo {
    String hostPackage;
    int hostApiVersion = 1;
    int hostMinApiVersion = 1;
    /** BCP-47, e.g. "zh-CN" / "en-US". */
    String locale;
}
